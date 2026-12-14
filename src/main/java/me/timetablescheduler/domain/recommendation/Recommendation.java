package me.timetablescheduler.domain.recommendation;

import me.timetablescheduler.domain.recommendation.type.RecommendationMatchType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.type.TaskStatus;
import me.timetablescheduler.domain.user.User;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.RecommendationException;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Recommendation {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "user_id", nullable = false)
	private User user;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "task_id", nullable = false)
	private Task task;

	@Column(nullable = false)
	private LocalDateTime recommendedStartAt;

	@Column(nullable = false)
	private LocalDateTime recommendedEndAt;

	@Column(nullable = false)
	private Integer rank;

	@Column(nullable = false)
	private Integer score;

	@Column(precision = 4, scale = 1)
	private BigDecimal fitScore;

	@Column(nullable = false, length = 500)
	private String reason;

	@Enumerated(EnumType.STRING)
	@Column(length = 32)
	private RecommendationMatchType matchType;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private RecommendationStatus status;

	@Column(length = 255)
	// SELECTED/SYNC_FAILED에서는 재시도에 사용할 예약 ID, SYNCED에서만 외부 확인이 완료된 ID다.
	private String googleEventId;

	@Column(length = 255)
	private String googleCalendarId;

	private LocalDateTime rescheduledStartAt;
	private LocalDateTime rescheduledEndAt;
	private LocalDateTime pendingRescheduleStartAt;

	@Column(length = 255)
	private String pendingRescheduleEtag;

	@Column(length = 36)
	private String scheduleRevision;

	@Column(nullable = false, updatable = false)
	private OffsetDateTime createdAt;

	@Column(nullable = false)
	private OffsetDateTime updatedAt;

	private Recommendation(
		User user,
		Task task,
		LocalDateTime recommendedStartAt,
		LocalDateTime recommendedEndAt,
		Integer rank,
		Integer score,
		String reason
	) {
		validateRequiredFields(user, task, recommendedStartAt, recommendedEndAt, rank, score, reason);
		validateSameUser(user, task);
		validateRank(rank);
		validateScore(score);
		validateRecommendedTime(task, recommendedStartAt, recommendedEndAt);

		this.user = user;
		this.task = task;
		this.recommendedStartAt = recommendedStartAt;
		this.recommendedEndAt = recommendedEndAt;
		this.rank = rank;
		this.score = score;
		this.reason = reason;
		this.status = RecommendationStatus.PROPOSED;
		this.createdAt = OffsetDateTime.now();
		this.updatedAt = OffsetDateTime.now();
	}

	public static Recommendation create(
		User user,
		Task task,
		LocalDateTime recommendedStartAt,
		LocalDateTime recommendedEndAt,
		Integer rank,
		Integer score,
		String reason
	) {
		return new Recommendation(user, task, recommendedStartAt, recommendedEndAt, rank, score, reason);
	}


	public static Recommendation create(
		User user, Task task, LocalDateTime start, LocalDateTime end,
		Integer rank, Integer score, String reason, RecommendationMatchType matchType
	) {
		return create(user, task, start, end, rank, score, reason, matchType, null);
	}

	public static Recommendation create(
		User user, Task task, LocalDateTime start, LocalDateTime end,
		Integer rank, Integer score, String reason, RecommendationMatchType matchType, BigDecimal fitScore
	) {
		if (fitScore != null && (fitScore.signum() < 0 || fitScore.compareTo(BigDecimal.valueOf(100)) > 0)) {
			throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION);
		}
		Recommendation recommendation = new Recommendation(user, task, start, end, rank, score, reason);
		recommendation.matchType = matchType;
		recommendation.fitScore = fitScore;
		return recommendation;
	}

	public void select() {
		validateSelectable();

		this.status = RecommendationStatus.SELECTED;
		this.updatedAt = OffsetDateTime.now();
	}

	public void validateSelectable() {
		validateStatus(RecommendationStatus.PROPOSED);
	}

	public void reserveCalendarSync(String eventId) {
		validateGoogleEventId(eventId);
		select();
		this.googleEventId = eventId;
	}

	public void reserveCalendarSync(String eventId, String calendarId) {
		reserveCalendarSync(eventId);
		this.googleCalendarId = calendarId;
	}

	public LocalDateTime currentStartAt() {
		return rescheduledStartAt == null ? recommendedStartAt : rescheduledStartAt;
	}

	public LocalDateTime currentEndAt() {
		return rescheduledEndAt == null ? recommendedEndAt : rescheduledEndAt;
	}

	public void reserveReschedule(LocalDateTime startAt, String etag, String revision, String calendarId) {
		validateStatus(RecommendationStatus.SYNCED);
		if (pendingRescheduleStartAt != null) {
			throw new RecommendationException(ExceptionCode.CONFLICT_USER_OPERATION);
		}
		this.googleCalendarId = calendarId;
		this.pendingRescheduleStartAt = startAt;
		this.pendingRescheduleEtag = etag;
		this.scheduleRevision = revision;
		this.updatedAt = OffsetDateTime.now();
	}

	public void finishReschedule(LocalDateTime endAt) {
		task.reschedule(pendingRescheduleStartAt, endAt);
		this.rescheduledStartAt = pendingRescheduleStartAt;
		this.rescheduledEndAt = endAt;
		clearReschedule();
	}

	public void clearReschedule() {
		this.pendingRescheduleStartAt = null;
		this.pendingRescheduleEtag = null;
		this.updatedAt = OffsetDateTime.now();
	}

	public void beginCancellation(String calendarId) {
		validateStatus(RecommendationStatus.SYNCED);
		if (pendingRescheduleStartAt != null) {
			throw new RecommendationException(ExceptionCode.CONFLICT_USER_OPERATION);
		}
		this.googleCalendarId = calendarId;
		this.status = RecommendationStatus.CANCEL_PENDING;
		this.updatedAt = OffsetDateTime.now();
	}

	public void finishCancellation() {
		validateStatus(RecommendationStatus.CANCEL_PENDING);
		task.cancel();
		this.status = RecommendationStatus.CANCELED;
		this.updatedAt = OffsetDateTime.now();
	}

	public void resumeCalendarSync() {
		validateCalendarSync();
		this.status = RecommendationStatus.SELECTED;
		this.updatedAt = OffsetDateTime.now();
	}

	public void validateCalendarSync() {
		if (!isCalendarSyncRetryable()) {
			throw new RecommendationException(ExceptionCode.GOOGLE_CALENDAR_SYNC_RECOVERY_REQUIRED);
		}
	}

	// 외부 등록의 성공 보장이 아니라, T08의 안전한 확인·복구를 시도할 수 있는 내부 상태다.
	public boolean isCalendarSyncRetryable() {
		return (status == RecommendationStatus.SELECTED || status == RecommendationStatus.SYNC_FAILED)
			&& googleEventId != null && !googleEventId.isBlank()
			&& task.getStatus() == TaskStatus.SCHEDULED
			&& recommendedStartAt.equals(task.getScheduledStartAt())
			&& recommendedEndAt.equals(task.getScheduledEndAt());
	}

	public void reject() {
		validateStatus(RecommendationStatus.PROPOSED);

		this.status = RecommendationStatus.REJECTED;
		this.updatedAt = OffsetDateTime.now();
	}

	public void expire() {
		validateStatus(RecommendationStatus.PROPOSED);

		this.status = RecommendationStatus.EXPIRED;
		this.updatedAt = OffsetDateTime.now();
	}

	public void sync(String googleEventId) {
		validateStatus(RecommendationStatus.SELECTED);
		validateGoogleEventId(googleEventId);
		if (this.googleEventId != null && !this.googleEventId.equals(googleEventId)) {
			throw new RecommendationException(ExceptionCode.GOOGLE_CALENDAR_EVENT_MISMATCH);
		}

		this.googleEventId = googleEventId;
		this.status = RecommendationStatus.SYNCED;
		this.updatedAt = OffsetDateTime.now();
	}

	public void failSync() {
		validateStatus(RecommendationStatus.SELECTED);

		this.status = RecommendationStatus.SYNC_FAILED;
		this.updatedAt = OffsetDateTime.now();
	}

	public void validateDeletable() {
		if (googleEventId != null || (status != RecommendationStatus.PROPOSED
			&& status != RecommendationStatus.REJECTED && status != RecommendationStatus.EXPIRED)) {
			throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION_STATUS_TRANSITION);
		}
	}

	private void validateSameUser(User user, Task task) {
		if (task.getUser().getId() != null && user.getId() != null) {
			if (!task.getUser().getId().equals(user.getId())) {
				throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION);
			}
			return;
		}

		if (task.getUser() != user) {
			throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION);
		}
	}

	private void validateRequiredFields(
		User user,
		Task task,
		LocalDateTime recommendedStartAt,
		LocalDateTime recommendedEndAt,
		Integer rank,
		Integer score,
		String reason
	) {
		if (user == null || task == null || recommendedStartAt == null || recommendedEndAt == null
			|| rank == null || score == null || reason == null || reason.isBlank()) {
			throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION);
		}
	}

	private void validateRank(Integer rank) {
		if (rank < 1) {
			throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION);
		}
	}

	private void validateScore(Integer score) {
		if (score < 0) {
			throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION);
		}
	}

	private void validateGoogleEventId(String googleEventId) {
		if (googleEventId == null || googleEventId.isBlank()) {
			throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION);
		}
	}

	private void validateRecommendedTime(
		Task task,
		LocalDateTime recommendedStartAt,
		LocalDateTime recommendedEndAt
	) {
		if (!recommendedStartAt.isBefore(recommendedEndAt)) {
			throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION_TIME);
		}

		if (Duration.between(recommendedStartAt, recommendedEndAt).toMinutes() != task.getDurationMinutes()) {
			throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION_TIME);
		}
	}

	private void validateStatus(RecommendationStatus expectedStatus) {
		if (status != expectedStatus) {
			throw new RecommendationException(ExceptionCode.INVALID_RECOMMENDATION_STATUS_TRANSITION);
		}
	}
}
