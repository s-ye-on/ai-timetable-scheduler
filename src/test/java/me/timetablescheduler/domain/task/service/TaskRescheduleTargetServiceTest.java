package me.timetablescheduler.domain.task.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import me.timetablescheduler.domain.recommendation.Recommendation;
import me.timetablescheduler.domain.recommendation.RecommendationRepository;
import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.TaskRepository;
import me.timetablescheduler.domain.task.type.TaskStatus;
import me.timetablescheduler.global.exception.TaskException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TaskRescheduleTargetServiceTest {
	private static final long USER_ID = 7L;
	private static final LocalDate DATE = LocalDate.of(2026, 12, 21);
	private static final LocalDateTime NOW = DATE.atTime(9, 0);

	@Mock private TaskRepository tasks;
	@Mock private RecommendationRepository recommendations;
	private TaskRescheduleTargetService service;

	@BeforeEach
	void 변경_대상_검색_서비스를_준비한다() {
		service = new TaskRescheduleTargetService(tasks, recommendations,
			Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
	}

	@Test
	void 현재_확정_시각과_일치하는_동기화_일정만_제목으로_찾는다() {
		Task exact = 일정(1L, "독서 모임", DATE.plusDays(2).atTime(18, 0), 120);
		Task partial = 일정(2L, "대학교 독서 모임", DATE.plusDays(3).atTime(17, 0), 60);
		Task other = 일치하지_않는_일정("영화 감상", DATE.plusDays(4).atTime(19, 0), 90);
		Recommendation exactRecommendation = 동기화됨(exact);
		Recommendation partialRecommendation = 동기화됨(partial);
		when(exact.getDurationMinutes()).thenReturn(120);
		when(partial.getDurationMinutes()).thenReturn(60);
		when(tasks.findAllByUserIdAndStatusAndScheduledStartAtAfter(org.mockito.ArgumentMatchers.eq(USER_ID),
			org.mockito.ArgumentMatchers.eq(TaskStatus.SCHEDULED), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(partial, other, exact));
		when(recommendations.findAllByUserIdAndTaskIdIn(org.mockito.ArgumentMatchers.eq(USER_ID), org.mockito.ArgumentMatchers.any()))
			.thenReturn(List.of(exactRecommendation, partialRecommendation));

		var result = service.find(USER_ID, new TaskRescheduleTargetService.Request(" 독서   모임 ", null, null, null));

		assertThat(result.total()).isEqualTo(2);
		assertThat(result.candidates()).extracting(TaskRescheduleTargetService.Candidate::taskId)
			.containsExactly(1L, 2L);
		assertThat(result.candidates().getFirst().durationMinutes()).isEqualTo(120);
		ArgumentCaptor<Collection<Long>> ids = taskIds();
		verify(recommendations).findAllByUserIdAndTaskIdIn(org.mockito.ArgumentMatchers.eq(USER_ID), ids.capture());
		assertThat(ids.getValue()).containsExactlyInAnyOrder(1L, 2L);
	}

	@Test
	void 이전에_옮긴_일정은_현재_확정_시각으로_찾는다() {
		Task moved = 일정(4L, "독서 모임", DATE.plusDays(20).atTime(20, 0), 120);
		Recommendation active = 동기화됨(moved);
		when(moved.getDurationMinutes()).thenReturn(120);
		when(tasks.findAllByUserIdAndStatusAndScheduledStartAtAfter(org.mockito.ArgumentMatchers.eq(USER_ID),
			org.mockito.ArgumentMatchers.eq(TaskStatus.SCHEDULED), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(moved));
		when(recommendations.findAllByUserIdAndTaskIdIn(org.mockito.ArgumentMatchers.eq(USER_ID), org.mockito.ArgumentMatchers.any()))
			.thenReturn(List.of(active));

		var result = service.find(USER_ID, new TaskRescheduleTargetService.Request("독서 모임", DATE.plusDays(20), null, null));

		assertThat(result.candidates()).singleElement().satisfies(candidate -> {
			assertThat(candidate.currentStartAt()).isEqualTo(DATE.plusDays(20).atTime(20, 0));
			assertThat(candidate.currentEndAt()).isEqualTo(DATE.plusDays(20).atTime(22, 0));
		});
	}

	@Test
	void 처리_중인_시간변경은_후보에서_제외하고_상태를_알린다() {
		Task task = 일정(5L, "독서 모임", DATE.plusDays(2).atTime(18, 0), 60);
		Recommendation active = 동기화됨(task);
		when(active.getPendingRescheduleStartAt()).thenReturn(DATE.plusDays(2).atTime(19, 0));
		when(tasks.findAllByUserIdAndStatusAndScheduledStartAtAfter(org.mockito.ArgumentMatchers.eq(USER_ID),
			org.mockito.ArgumentMatchers.eq(TaskStatus.SCHEDULED), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(task));
		when(recommendations.findAllByUserIdAndTaskIdIn(org.mockito.ArgumentMatchers.eq(USER_ID), org.mockito.ArgumentMatchers.any()))
			.thenReturn(List.of(active));

		var result = service.find(USER_ID, new TaskRescheduleTargetService.Request("독서 모임", null, null, null));

		assertThat(result.candidates()).isEmpty();
		assertThat(result.total()).isZero();
		assertThat(result.hasPendingChange()).isTrue();
	}

	@Test
	void 취소_확인_중인_동기화_일정도_후보에서_제외하고_상태를_알린다() {
		Task task = 일정(6L, "독서 모임", DATE.plusDays(2).atTime(18, 0), 60);
		Recommendation active = 동기화됨(task);
		when(active.getStatus()).thenReturn(RecommendationStatus.CANCEL_PENDING);
		when(tasks.findAllByUserIdAndStatusAndScheduledStartAtAfter(org.mockito.ArgumentMatchers.eq(USER_ID),
			org.mockito.ArgumentMatchers.eq(TaskStatus.SCHEDULED), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(task));
		when(recommendations.findAllByUserIdAndTaskIdIn(org.mockito.ArgumentMatchers.eq(USER_ID), org.mockito.ArgumentMatchers.any()))
			.thenReturn(List.of(active));

		var result = service.find(USER_ID, new TaskRescheduleTargetService.Request("독서 모임", null, null, null));

		assertThat(result.candidates()).isEmpty();
		assertThat(result.hasPendingChange()).isTrue();
	}

	@Test
	void 다른_사용자_일정은_조회에_포함되지_않는다() {
		when(tasks.findAllByUserIdAndStatusAndScheduledStartAtAfter(org.mockito.ArgumentMatchers.eq(USER_ID),
			org.mockito.ArgumentMatchers.eq(TaskStatus.SCHEDULED), org.mockito.ArgumentMatchers.any())).thenReturn(List.of());

		var result = service.find(USER_ID, new TaskRescheduleTargetService.Request("독서 모임", null, null, null));

		assertThat(result.candidates()).isEmpty();
		assertThat(result.hasPendingChange()).isFalse();
		verifyNoMoreInteractions(recommendations);
	}

	@Test
	void 제목과_날짜가_모두_없거나_초단위_시각이면_검색하지_않는다() {
		assertThatThrownBy(() -> service.find(USER_ID, new TaskRescheduleTargetService.Request(" ", null, null, null)))
			.isInstanceOf(TaskException.class);
		assertThatThrownBy(() -> service.find(USER_ID,
			new TaskRescheduleTargetService.Request(null, DATE, java.time.LocalTime.of(18, 0, 1), null)))
			.isInstanceOf(TaskException.class);
		verifyNoMoreInteractions(tasks, recommendations);
	}

	@Test
	void 공백_차이는_같은_제목으로_찾고_아주_큰_페이지는_빈_목록을_반환한다() {
		Task task = 일정(9L, "독서 모임", DATE.plusDays(2).atTime(18, 0), 60);
		Recommendation active = 동기화됨(task);
		when(task.getDurationMinutes()).thenReturn(60);
		when(tasks.findAllByUserIdAndStatusAndScheduledStartAtAfter(org.mockito.ArgumentMatchers.eq(USER_ID),
			org.mockito.ArgumentMatchers.eq(TaskStatus.SCHEDULED), org.mockito.ArgumentMatchers.any())).thenReturn(List.of(task));
		when(recommendations.findAllByUserIdAndTaskIdIn(org.mockito.ArgumentMatchers.eq(USER_ID), org.mockito.ArgumentMatchers.any()))
			.thenReturn(List.of(active));

		var result = service.find(USER_ID, new TaskRescheduleTargetService.Request("독서모임", null, null, Integer.MAX_VALUE));

		assertThat(result.total()).isEqualTo(1);
		assertThat(result.candidates()).isEmpty();
	}

	private Task 일정(Long id, String title, LocalDateTime start, int durationMinutes) {
		Task task = mock(Task.class);
		when(task.getId()).thenReturn(id);
		when(task.getTitle()).thenReturn(title);
		when(task.getStatus()).thenReturn(TaskStatus.SCHEDULED);
		when(task.getScheduledStartAt()).thenReturn(start);
		when(task.getScheduledEndAt()).thenReturn(start.plusMinutes(durationMinutes));
		return task;
	}

	private Task 일치하지_않는_일정(String title, LocalDateTime start, int durationMinutes) {
		Task task = mock(Task.class);
		when(task.getTitle()).thenReturn(title);
		when(task.getStatus()).thenReturn(TaskStatus.SCHEDULED);
		when(task.getScheduledStartAt()).thenReturn(start);
		when(task.getScheduledEndAt()).thenReturn(start.plusMinutes(durationMinutes));
		return task;
	}

	private Recommendation 동기화됨(Task task) {
		Recommendation recommendation = mock(Recommendation.class);
		LocalDateTime currentStartAt = task.getScheduledStartAt();
		LocalDateTime currentEndAt = task.getScheduledEndAt();
		when(recommendation.getTask()).thenReturn(task);
		when(recommendation.getStatus()).thenReturn(RecommendationStatus.SYNCED);
		when(recommendation.getGoogleEventId()).thenReturn("test-event");
		when(recommendation.currentStartAt()).thenReturn(currentStartAt);
		when(recommendation.currentEndAt()).thenReturn(currentEndAt);
		return recommendation;
	}

	@SuppressWarnings("unchecked")
	private ArgumentCaptor<Collection<Long>> taskIds() {
		return ArgumentCaptor.forClass(Collection.class);
	}
}
