package me.timetablescheduler.domain.task.service;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import me.timetablescheduler.domain.recommendation.Recommendation;
import me.timetablescheduler.domain.recommendation.RecommendationRepository;
import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.TaskRepository;
import me.timetablescheduler.domain.task.type.TaskStatus;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.TaskException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TaskRescheduleTargetService {
	private static final int PAGE_SIZE = 5;
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private final TaskRepository tasks;
	private final RecommendationRepository recommendations;
	private final Clock clock;

	public record Request(
		@Size(max = 100, message = "일정 제목은 100자를 넘어갈 수 없습니다.") String title,
		LocalDate date,
		LocalTime startTime,
		@Min(value = 0, message = "페이지는 0 이상이어야 합니다.") Integer page
	) {
		public int pageOrFirst() {
			return page == null ? 0 : page;
		}
	}

	public record Candidate(
		Long taskId,
		String title,
		LocalDateTime currentStartAt,
		LocalDateTime currentEndAt,
		Integer durationMinutes,
		String scheduleRevision
	) {}

	public record Result(List<Candidate> candidates, int total, boolean hasPendingChange) {}

	public Result find(Long userId, Request request) {
		validateRequest(request);
		LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), SEOUL);
		List<Task> scheduled = tasks.findAllByUserIdAndStatusAndScheduledStartAtAfter(userId, TaskStatus.SCHEDULED, now);
		if (scheduled.isEmpty()) {
			return new Result(List.of(), 0, false);
		}

		List<Task> matchingTasks = scheduled.stream()
			.filter(task -> task.getStatus() == TaskStatus.SCHEDULED)
			.filter(task -> matches(task, request))
			.toList();
		if (matchingTasks.isEmpty()) {
			return new Result(List.of(), 0, false);
		}
		Map<Long, List<Recommendation>> byTaskId = recommendations
			.findAllByUserIdAndTaskIdIn(userId, matchingTasks.stream().map(Task::getId).toList())
			.stream()
			.collect(Collectors.groupingBy(item -> item.getTask().getId()));
		List<MatchedTarget> matched = matchingTasks.stream()
			.map(task -> new MatchedTarget(task, activeRecommendation(task, byTaskId.getOrDefault(task.getId(), List.of()))))
			.toList();
		boolean hasPendingChange = matchingTasks.stream().anyMatch(task ->
			hasPendingOperation(task, byTaskId.getOrDefault(task.getId(), List.of())));
		String title = normalizedTitle(request.title());
		Comparator<MatchedTarget> order = Comparator
			.comparing((MatchedTarget item) -> !normalizedTitle(item.task().getTitle()).equals(title))
			.thenComparing(item -> item.task().getScheduledStartAt())
			.thenComparing(item -> item.task().getId());
		List<Candidate> candidates = matched.stream()
			.filter(item -> item.active() != null)
			.filter(item -> item.active().getPendingRescheduleStartAt() == null)
			.filter(item -> item.active().currentStartAt().isAfter(now))
			.sorted(order)
			.map(item -> candidate(item.task(), item.active()))
			.toList();
		long requestedOffset = (long) request.pageOrFirst() * PAGE_SIZE;
		int from = (int) Math.min(requestedOffset, candidates.size());
		int to = Math.min(from + PAGE_SIZE, candidates.size());
		return new Result(candidates.subList(from, to), candidates.size(), hasPendingChange);
	}

	private void validateRequest(Request request) {
		if (request == null || request.pageOrFirst() < 0 || (isBlank(request.title()) && request.date() == null)) {
			throw new TaskException(ExceptionCode.INVALID_TASK);
		}
		if (request != null && request.startTime() != null
			&& (request.startTime().getSecond() != 0 || request.startTime().getNano() != 0)) {
			throw new TaskException(ExceptionCode.INVALID_TASK);
		}
	}

	private boolean matches(Task task, Request request) {
		if (task.getScheduledStartAt() == null || task.getScheduledEndAt() == null) {
			return false;
		}
		if (request.date() != null && !task.getScheduledStartAt().toLocalDate().equals(request.date())) {
			return false;
		}
		if (request.startTime() != null && !task.getScheduledStartAt().toLocalTime().equals(request.startTime())) {
			return false;
		}
		String requestedTitle = normalizedTitle(request.title());
		return requestedTitle.isEmpty() || normalizedTitle(task.getTitle()).contains(requestedTitle);
	}

	private Recommendation activeRecommendation(Task task, Collection<Recommendation> recommendations) {
		List<Recommendation> active = recommendations.stream()
			.filter(item -> item.getStatus() == RecommendationStatus.SYNCED)
			.filter(item -> item.getGoogleEventId() != null && !item.getGoogleEventId().isBlank())
			.filter(item -> Objects.equals(item.currentStartAt(), task.getScheduledStartAt()))
			.filter(item -> Objects.equals(item.currentEndAt(), task.getScheduledEndAt()))
			.toList();
		return active.size() == 1 ? active.getFirst() : null;
	}

	private boolean hasPendingOperation(Task task, Collection<Recommendation> recommendations) {
		return recommendations.stream()
			.filter(item -> item.getGoogleEventId() != null && !item.getGoogleEventId().isBlank())
			.filter(item -> Objects.equals(item.currentStartAt(), task.getScheduledStartAt()))
			.filter(item -> Objects.equals(item.currentEndAt(), task.getScheduledEndAt()))
			.anyMatch(item -> item.getPendingRescheduleStartAt() != null
				|| item.getStatus() == RecommendationStatus.CANCEL_PENDING);
	}

	private Candidate candidate(Task task, Recommendation active) {
		return new Candidate(
			task.getId(),
			task.getTitle(),
			active.currentStartAt(),
			active.currentEndAt(),
			task.getDurationMinutes(),
			active.getScheduleRevision()
		);
	}

	private String normalizedTitle(String title) {
		return isBlank(title) ? "" : title.trim().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
	}

	private boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	private record MatchedTarget(Task task, Recommendation active) {}
}
