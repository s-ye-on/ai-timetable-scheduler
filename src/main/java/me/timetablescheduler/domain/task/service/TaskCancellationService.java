package me.timetablescheduler.domain.task.service;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import me.timetablescheduler.domain.calendar.CalendarService;
import me.timetablescheduler.domain.recommendation.Recommendation;
import me.timetablescheduler.domain.recommendation.RecommendationRepository;
import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.TaskRepository;
import me.timetablescheduler.domain.task.type.TaskStatus;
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
public class TaskCancellationService {
	private final TaskRepository taskRepository;
	private final RecommendationRepository recommendationRepository;
	private final CalendarService calendarService;
	private final UserReader userReader;
	private final EntityManager entityManager;
	private final PlatformTransactionManager transactionManager;

	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public void cancel(Long taskId, Long userId) {
		var transaction = new TransactionTemplate(transactionManager);
		// 취소 의도를 먼저 커밋한다. 외부 삭제 뒤 DB에 문제가 생겨도 같은 이벤트를 확인할 수 있다.
		transaction.executeWithoutResult(status -> reserveCancellation(taskId, userId));
		transaction.executeWithoutResult(status -> completeCancellation(taskId, userId));
	}

	private void reserveCancellation(Long taskId, Long userId) {
		Task task = lockAndRead(taskId, userId);
		if (task.getStatus() == TaskStatus.CANCELED) return;
		Recommendation recommendation = findCancellationTarget(task);
		if (recommendation.getStatus() == RecommendationStatus.CANCEL_PENDING) return;

		String calendarId = recommendation.getGoogleCalendarId();
		if (calendarId == null) {
			calendarId = calendarService.resolvePrimaryCalendarId(userId);
			if (!calendarService.hasMatchingEvent(userId, recommendation.getGoogleEventId(), task.getTitle(),
				task.getDescription(), task.getScheduledStartAt(), task.getScheduledEndAt())) {
				throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_CANCELLATION_UNCONFIRMED);
			}
		}
		recommendation.beginCancellation(calendarId);
	}

	private void completeCancellation(Long taskId, Long userId) {
		Task task = lockAndRead(taskId, userId);
		if (task.getStatus() == TaskStatus.CANCELED) return;
		Recommendation recommendation = findCancellationTarget(task);
		if (recommendation.getStatus() != RecommendationStatus.CANCEL_PENDING) {
			throw new TaskException(ExceptionCode.INVALID_TASK_STATUS_TRANSITION);
		}
		calendarService.deleteAppEvent(userId, recommendation.getGoogleCalendarId(), recommendation.getGoogleEventId());
		recommendation.finishCancellation();
	}

	private Task lockAndRead(Long taskId, Long userId) {
		entityManager.clear();
		userReader.readForUpdate(userId);
		return taskRepository.findByIdAndUserId(taskId, userId)
			.orElseThrow(() -> new TaskException(ExceptionCode.NOT_FOUND_TASK));
	}

	private Recommendation findCancellationTarget(Task task) {
		if (task.getStatus() != TaskStatus.SCHEDULED) {
			throw new TaskException(ExceptionCode.INVALID_TASK_STATUS_TRANSITION);
		}
		var candidates = recommendationRepository.findAllByTaskIdAndUserId(task.getId(), task.getUser().getId())
			.stream()
			.filter(candidate -> candidate.getStatus() == RecommendationStatus.SYNCED
				|| candidate.getStatus() == RecommendationStatus.CANCEL_PENDING)
			.filter(candidate -> candidate.getGoogleEventId() != null
				&& candidate.getRecommendedStartAt().equals(task.getScheduledStartAt())
				&& candidate.getRecommendedEndAt().equals(task.getScheduledEndAt()))
			.toList();
		if (candidates.size() != 1) {
			throw new TaskException(ExceptionCode.INVALID_TASK_STATUS_TRANSITION);
		}
		return candidates.getFirst();
	}
}
