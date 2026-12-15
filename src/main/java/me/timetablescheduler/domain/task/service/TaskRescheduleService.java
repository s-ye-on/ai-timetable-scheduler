package me.timetablescheduler.domain.task.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import me.timetablescheduler.domain.calendar.CalendarService;
import me.timetablescheduler.domain.calendar.external.GoogleCalendarClient.EventTiming;
import me.timetablescheduler.domain.preference.Preference;
import me.timetablescheduler.domain.preference.PreferenceRepository;
import me.timetablescheduler.domain.recommendation.Recommendation;
import me.timetablescheduler.domain.recommendation.RecommendationRepository;
import me.timetablescheduler.domain.recommendation.policy.BusyBlock;
import me.timetablescheduler.domain.recommendation.policy.CandidateSelection;
import me.timetablescheduler.domain.recommendation.policy.CandidateSlot;
import me.timetablescheduler.domain.recommendation.policy.RecommendationPolicy;
import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.TaskRepository;
import me.timetablescheduler.domain.task.type.RescheduleScope;
import me.timetablescheduler.domain.task.type.TaskStatus;
import me.timetablescheduler.domain.timetable.TimetableSlotRepository;
import me.timetablescheduler.domain.user.reader.UserReader;
import me.timetablescheduler.global.exception.CalendarException;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.TaskException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class TaskRescheduleService {
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private final TaskRepository tasks;
	private final RecommendationRepository recommendations;
	private final PreferenceRepository preferences;
	private final TimetableSlotRepository timetable;
	private final UserReader users;
	private final RecommendationPolicy policy;
	private final CalendarService calendar;
	private final EntityManager entityManager;
	private final PlatformTransactionManager transactionManager;
	private final Clock clock;

	public enum Outcome { CHANGED, UNCHANGED, PENDING, RETRYABLE, EXTERNAL_CHANGE }

	public enum RecoveryAction { CHECK, RETRY, KEEP }

	public record Result(Outcome outcome) {}

	public record MoveOption(LocalDateTime startAt, LocalDateTime endAt, BigDecimal fitScore, String reason) {}

	public record Options(LocalDateTime currentStartAt, LocalDateTime currentEndAt, String scheduleRevision,
		List<MoveOption> candidates) {}

	@Transactional
	public Options options(Long userId, Long taskId, RescheduleScope scope) {
		Recommendation active = lockAndRead(userId, taskId);
		validateMovable(active);
		Task task = active.getTask();
		Preference preference = preferences.findByUserId(userId).orElseGet(() -> Preference.createDefault(task.getUser()));
		LocalDateTime now = now();
		var dates = policy.resolveMoveDates(task, scope, now.toLocalDate());
		String calendarId = calendarId(userId, active);
		verifyCurrentEvent(userId, active, calendarId);
		if (dates.isEmpty()) {
			return new Options(active.currentStartAt(), active.currentEndAt(), active.getScheduleRevision(), List.of());
		}
		int gap = preference.getMinimumGapMinutes();
		var busy = moveBusyBlocks(userId, active, calendarId,
			dates.getFirst().atTime(preference.getScheduleStartTime()).minusMinutes(gap),
			dates.getLast().atTime(preference.getScheduleEndTime()).plusMinutes(gap));
		var previouslyOffered = previousOptions(active, userId);
		var candidates = policy.generateMoveCandidates(task, preference,
			timetable.findAllByUserIdOrderByDayOfWeekAscStartTimeAsc(userId),
			tasks.findAllByUserIdAndStatus(userId, TaskStatus.SCHEDULED), busy, now, dates);
		LocalDateTime latest = now();
		if (!latest.isBefore(active.currentStartAt())) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_STALE);
		}
		var ranked = CandidateSelection.selectDiverseCandidates(candidates.stream()
			.filter(candidate -> latest.isBefore(candidate.startAt()))
			.filter(candidate -> !excludedOption(active, previouslyOffered, candidate.startAt(), candidate.endAt()))
			.sorted(Comparator.comparingInt(CandidateSlot::score).reversed())
			.toList());
		var score = policy.scorePolicyForMove(task, preference, now.toLocalDate(), dates);
		var options = ranked.stream()
			.map(candidate -> new MoveOption(candidate.startAt(), candidate.endAt(), score.fitScore(candidate), candidate.reason()))
			.sorted(Comparator.comparing(MoveOption::fitScore).reversed())
			.toList();
		return new Options(active.currentStartAt(), active.currentEndAt(), active.getScheduleRevision(), options);
	}

	public Result start(Long userId, Long taskId, LocalDateTime startAt, UUID expectedRevision, RescheduleScope scope) {
		var transaction = new TransactionTemplate(transactionManager);
		String revision = transaction.execute(status -> reserve(userId, taskId, startAt, expectedRevision, scope));
		return transaction.execute(status -> resolve(userId, taskId, revision, RecoveryAction.RETRY));
	}

	public Result resolve(Long userId, Long taskId, UUID revision, RecoveryAction action) {
		return new TransactionTemplate(transactionManager)
			.execute(status -> resolve(userId, taskId, revision.toString(), action));
	}

	private String reserve(Long userId, Long taskId, LocalDateTime startAt, UUID expectedRevision, RescheduleScope scope) {
		Recommendation active = lockAndRead(userId, taskId);
		validateMovable(active);
		if (!Objects.equals(active.getScheduleRevision(), Objects.toString(expectedRevision, null))
			|| active.currentStartAt().equals(startAt)) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_STALE);
		}
		if (startAt.getSecond() != 0 || startAt.getNano() != 0 || startAt.getYear() > 9999) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_CONDITIONS);
		}
		Task task = active.getTask();
		LocalDateTime endAt = startAt.plusMinutes(task.getDurationMinutes());
		Preference preference = preferences.findByUserId(userId).orElseGet(() -> Preference.createDefault(task.getUser()));
		validateConditions(task, preference, startAt, endAt);
		if (scope != null && (!policy.meetsMoveConditions(task, preference, startAt, endAt, now())
			|| !policy.resolveMoveDates(task, scope, now().toLocalDate()).contains(startAt.toLocalDate())
			|| excludedOption(active, previousOptions(active, userId), startAt, endAt))) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_CONDITIONS);
		}

		String calendarId = calendarId(userId, active);
		EventTiming observed = verifyCurrentEvent(userId, active, calendarId);
		validateAvailability(userId, active, preference, calendarId, startAt, endAt);
		String revision = UUID.randomUUID().toString();
		active.reserveReschedule(startAt, observed.etag(), revision, calendarId);
		return revision;
	}

	private void validateMovable(Recommendation active) {
		if (active.getPendingRescheduleStartAt() != null) {
			throw new TaskException(ExceptionCode.CONFLICT_USER_OPERATION);
		}
		if (!active.currentStartAt().isAfter(now())) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_STALE);
		}
	}

	private String calendarId(Long userId, Recommendation active) {
		return active.getGoogleCalendarId() != null ? active.getGoogleCalendarId() : calendar.resolvePrimaryCalendarId(userId);
	}

	private EventTiming verifyCurrentEvent(Long userId, Recommendation active, String calendarId) {
		EventTiming observed = calendar.readMovableEvent(userId, calendarId, active.getGoogleEventId());
		if (!observed.matches(active.currentStartAt(), active.currentEndAt())) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_MISMATCH);
		}
		return observed;
	}

	private List<Recommendation> previousOptions(Recommendation active, Long userId) {
		// Selection rejects the siblings in its current batch. Earlier batches were expired.
		return recommendations.findAllByTaskIdAndUserIdAndStatus(active.getTask().getId(), userId, RecommendationStatus.REJECTED);
	}

	private boolean excludedOption(Recommendation active, List<Recommendation> rejected, LocalDateTime start, LocalDateTime end) {
		return active.currentStartAt().equals(start) && active.currentEndAt().equals(end)
			|| active.getRecommendedStartAt().equals(start) && active.getRecommendedEndAt().equals(end)
			|| rejected.stream().anyMatch(item -> item.getRecommendedStartAt().equals(start) && item.getRecommendedEndAt().equals(end));
	}

	private Result resolve(Long userId, Long taskId, String revision, RecoveryAction action) {
		Recommendation active = lockAndRead(userId, taskId);
		if (!revision.equals(active.getScheduleRevision()) || active.getPendingRescheduleStartAt() == null) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_STALE);
		}
		LocalDateTime startAt = active.getPendingRescheduleStartAt();
		LocalDateTime endAt = startAt.plusMinutes(active.getTask().getDurationMinutes());
		String calendarId = active.getGoogleCalendarId();
		String eventId = active.getGoogleEventId();
		EventTiming observed = calendar.readMovableEvent(userId, calendarId, eventId);
		Result result = reconcile(active, observed, startAt, endAt);
		if (action == RecoveryAction.CHECK || result.outcome() != Outcome.RETRYABLE) {
			return result;
		}

		if (action == RecoveryAction.RETRY) {
			Task task = active.getTask();
			Preference preference = preferences.findByUserId(userId).orElseGet(() -> Preference.createDefault(task.getUser()));
			validateConditions(task, preference, startAt, endAt);
			validateAvailability(userId, active, preference, calendarId, startAt, endAt);
			validateConditions(task, preference, startAt, endAt);
		}

		try {
			EventTiming changed = action == RecoveryAction.KEEP
				? calendar.keepEventTime(userId, calendarId, eventId, active.getPendingRescheduleEtag(), revision)
				: calendar.changeEventTime(userId, calendarId, eventId, active.getPendingRescheduleEtag(), startAt, endAt);
			return reconcile(active, changed, startAt, endAt);
		} catch (CalendarException failure) {
			// The previous revision guards any explicit retry. A failed response does not prove the write failed.
			try {
				EventTiming latest = calendar.readMovableEvent(userId, calendarId, eventId);
				return reconcile(active, latest, startAt, endAt);
			} catch (CalendarException lookupFailure) {
				return new Result(Outcome.PENDING);
			}
		}
	}

	private Result reconcile(Recommendation active, EventTiming event, LocalDateTime startAt, LocalDateTime endAt) {
		if (event.matches(startAt, endAt)) {
			active.finishReschedule(endAt);
			return new Result(Outcome.CHANGED);
		}
		if (!event.matches(active.currentStartAt(), active.currentEndAt())) {
			return new Result(Outcome.EXTERNAL_CHANGE);
		}
		if (event.etag().equals(active.getPendingRescheduleEtag())) {
			return new Result(Outcome.RETRYABLE);
		}
		// An older conditional write cannot succeed against the newer revision.
		active.clearReschedule();
		return new Result(Outcome.UNCHANGED);
	}

	private Recommendation lockAndRead(Long userId, Long taskId) {
		entityManager.clear();
		users.readForUpdate(userId);
		Task task = tasks.findByIdAndUserId(taskId, userId)
			.orElseThrow(() -> new TaskException(ExceptionCode.NOT_FOUND_TASK));
		if (task.getStatus() != TaskStatus.SCHEDULED) {
			throw new TaskException(ExceptionCode.INVALID_TASK_STATUS_TRANSITION);
		}
		var current = recommendations.findAllByTaskIdAndUserId(taskId, userId).stream()
			.filter(item -> item.getStatus() == RecommendationStatus.SYNCED && item.getGoogleEventId() != null)
			.filter(item -> item.currentStartAt().equals(task.getScheduledStartAt())
				&& item.currentEndAt().equals(task.getScheduledEndAt()))
			.toList();
		if (current.size() != 1) {
			throw new TaskException(ExceptionCode.INVALID_TASK_STATUS_TRANSITION);
		}
		return current.getFirst();
	}

	private void validateConditions(Task task, Preference preference, LocalDateTime startAt, LocalDateTime endAt) {
		if (!policy.canMoveTo(task, preference, startAt, endAt, now())) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_CONDITIONS);
		}
	}

	private void validateAvailability(Long userId, Recommendation active, Preference preference, String calendarId,
		LocalDateTime startAt, LocalDateTime endAt) {
		int gap = preference.getMinimumGapMinutes();
		var busy = moveBusyBlocks(userId, active, calendarId, startAt.minusMinutes(gap), endAt.plusMinutes(gap));
		if (!policy.isMoveTimeFree(active.getTask(), preference, timetable.findAllByUserIdOrderByDayOfWeekAscStartTimeAsc(userId),
			tasks.findAllByUserIdAndStatus(userId, TaskStatus.SCHEDULED), busy, startAt, endAt)) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_CONFLICT);
		}
	}

	private List<BusyBlock> moveBusyBlocks(Long userId, Recommendation active, String calendarId,
		LocalDateTime from, LocalDateTime to) {
		var busy = new ArrayList<>(calendar.getBusyBlocksExceptEvent(userId, calendarId, active.getGoogleEventId(), from, to));
		for (Recommendation pending : recommendations.findAllByUserIdAndPendingRescheduleStartAtIsNotNull(userId)) {
			if (!Objects.equals(active.getId(), pending.getId())) {
				LocalDateTime reserved = pending.getPendingRescheduleStartAt();
				busy.add(new BusyBlock(reserved, reserved.plusMinutes(pending.getTask().getDurationMinutes())));
			}
		}
		return busy;
	}

	private LocalDateTime now() {
		return LocalDateTime.ofInstant(clock.instant(), SEOUL);
	}
}
