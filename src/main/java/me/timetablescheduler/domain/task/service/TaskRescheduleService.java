package me.timetablescheduler.domain.task.service;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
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
import me.timetablescheduler.domain.recommendation.policy.RecommendationPolicy;
import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.TaskRepository;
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

	public Result start(Long userId, Long taskId, LocalDateTime startAt, UUID expectedRevision) {
		var transaction = new TransactionTemplate(transactionManager);
		String revision = transaction.execute(status -> reserve(userId, taskId, startAt, expectedRevision));
		return transaction.execute(status -> resolve(userId, taskId, revision, RecoveryAction.RETRY));
	}

	public Result resolve(Long userId, Long taskId, UUID revision, RecoveryAction action) {
		return new TransactionTemplate(transactionManager)
			.execute(status -> resolve(userId, taskId, revision.toString(), action));
	}

	private String reserve(Long userId, Long taskId, LocalDateTime startAt, UUID expectedRevision) {
		Recommendation active = lockAndRead(userId, taskId);
		if (active.getPendingRescheduleStartAt() != null) {
			throw new TaskException(ExceptionCode.CONFLICT_USER_OPERATION);
		}
		if (!Objects.equals(active.getScheduleRevision(), Objects.toString(expectedRevision, null))
			|| !active.currentStartAt().isAfter(now()) || active.currentStartAt().equals(startAt)) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_STALE);
		}
		if (startAt.getSecond() != 0 || startAt.getNano() != 0 || startAt.getYear() > 9999) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_CONDITIONS);
		}
		Task task = active.getTask();
		LocalDateTime endAt = startAt.plusMinutes(task.getDurationMinutes());
		Preference preference = preferences.findByUserId(userId).orElseGet(() -> Preference.createDefault(task.getUser()));
		validateConditions(task, preference, startAt, endAt);

		String calendarId = active.getGoogleCalendarId();
		if (calendarId == null) {
			calendarId = calendar.resolvePrimaryCalendarId(userId);
		}
		EventTiming observed = calendar.readMovableEvent(userId, calendarId, active.getGoogleEventId());
		if (!observed.matches(active.currentStartAt(), active.currentEndAt())) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_MISMATCH);
		}
		validateAvailability(userId, active, preference, calendarId, startAt, endAt);
		String revision = UUID.randomUUID().toString();
		active.reserveReschedule(startAt, observed.etag(), revision, calendarId);
		return revision;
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
		var busy = new ArrayList<>(calendar.getBusyBlocksExceptEvent(userId, calendarId, active.getGoogleEventId(),
			startAt.minusMinutes(gap), endAt.plusMinutes(gap)));
		for (Recommendation pending : recommendations.findAllByUserIdAndPendingRescheduleStartAtIsNotNull(userId)) {
			if (!Objects.equals(active.getId(), pending.getId())) {
				LocalDateTime reserved = pending.getPendingRescheduleStartAt();
				busy.add(new BusyBlock(reserved, reserved.plusMinutes(pending.getTask().getDurationMinutes())));
			}
		}
		if (!policy.isMoveTimeFree(active.getTask(), preference, timetable.findAllByUserIdOrderByDayOfWeekAscStartTimeAsc(userId),
			tasks.findAllByUserIdAndStatus(userId, TaskStatus.SCHEDULED), busy, startAt, endAt)) {
			throw new TaskException(ExceptionCode.TASK_RESCHEDULE_CONFLICT);
		}
	}

	private LocalDateTime now() {
		return LocalDateTime.ofInstant(clock.instant(), SEOUL);
	}
}
