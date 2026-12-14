package me.timetablescheduler.domain.recommendation.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import me.timetablescheduler.domain.calendar.CalendarService;
import me.timetablescheduler.domain.preference.Preference;
import me.timetablescheduler.domain.preference.PreferenceRepository;
import me.timetablescheduler.domain.preference.type.DeadlineTiming;
import me.timetablescheduler.domain.preference.type.ScheduleDensity;
import me.timetablescheduler.domain.recommendation.Recommendation;
import me.timetablescheduler.domain.recommendation.RecommendationRepository;
import me.timetablescheduler.domain.recommendation.dto.RecommendationResponse;
import me.timetablescheduler.domain.recommendation.policy.CandidateSlot;
import me.timetablescheduler.domain.recommendation.policy.RecommendationPolicy;
import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;
import me.timetablescheduler.domain.recommendation.type.PreferredTimeRange;
import me.timetablescheduler.domain.task.type.TaskStatus;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.TaskRepository;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.domain.task.type.TaskPriority;
import me.timetablescheduler.domain.timetable.TimetableSlotRepository;
import me.timetablescheduler.domain.user.User;
import me.timetablescheduler.domain.user.reader.UserReader;
import me.timetablescheduler.global.exception.CalendarException;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.TaskException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

class RecommendationServiceTest {
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 5, 18, 0, 0);
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-05-17T15:00:00Z"), ZoneOffset.UTC);

	private RecommendationRepository recommendationRepository;
	private TaskRepository taskRepository;
	private PreferenceRepository preferenceRepository;
	private TimetableSlotRepository timetableSlotRepository;
	private UserReader userReader;
	private RecommendationPolicy recommendationPolicy;
	private CalendarService calendarService;
	private RecommendationService recommendationService;

	@BeforeEach
	void 테스트_준비() {
		recommendationRepository = Mockito.mock(RecommendationRepository.class);
		taskRepository = Mockito.mock(TaskRepository.class);
		preferenceRepository = Mockito.mock(PreferenceRepository.class);
		timetableSlotRepository = Mockito.mock(TimetableSlotRepository.class);
		userReader = Mockito.mock(UserReader.class);
		recommendationPolicy = Mockito.mock(RecommendationPolicy.class);
		Mockito.doCallRealMethod().when(recommendationPolicy).resolveCandidateDates(Mockito.any(), Mockito.any());
		when(recommendationPolicy.scorePolicyFor(Mockito.any(), Mockito.any(), Mockito.any()))
			.thenAnswer(call -> new RecommendationPolicy(CLOCK).scorePolicyFor(
				call.getArgument(0), call.getArgument(1), call.getArgument(2)));
		calendarService = Mockito.mock(CalendarService.class);
		recommendationService = new RecommendationService(
			recommendationRepository,
			taskRepository,
			preferenceRepository,
			timetableSlotRepository,
			userReader,
			recommendationPolicy,
			calendarService,
			CLOCK, Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class), Mockito.mock(jakarta.persistence.EntityManager.class)
		);
	}

	@ParameterizedTest
	@CsvSource({"2026-05-18T00:30:00Z, 2", "2026-05-18T02:00:00Z, 0"})
	void 외부_조회_중_지난_후보는_최종_선정에서_제외한다(Instant finishedAt, int expectedCount) {
		Clock advancingClock = Mockito.mock(Clock.class);
		when(advancingClock.instant()).thenReturn(Instant.parse("2026-05-18T00:00:00Z"), finishedAt);
		recommendationService = new RecommendationService(
			recommendationRepository, taskRepository, preferenceRepository, timetableSlotRepository, userReader,
			new RecommendationPolicy(advancingClock), calendarService, advancingClock, Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class), Mockito.mock(jakarta.persistence.EntityManager.class));
		User user = 사용자_생성(1L);
		Task task = Task.create(user, "과제", TaskCategory.ASSIGNMENT, 30,
			LocalDate.of(2026, 5, 18), null, null, null, null, null, TaskPriority.LOW, "시간 경계");
		Preference preference = Preference.create(user, PreferredTimeRange.ANYTIME,
			LocalTime.of(9, 0), LocalTime.of(11, 0), 0, ScheduleDensity.BALANCED, DeadlineTiming.BALANCED);
		when(userReader.readForUpdate(1L)).thenReturn(user);
		when(taskRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(task));
		when(preferenceRepository.findByUserId(1L)).thenReturn(Optional.of(preference));
		when(timetableSlotRepository.findAllByUserIdOrderByDayOfWeekAscStartTimeAsc(1L)).thenReturn(List.of());
		when(taskRepository.findAllByUserIdAndStatus(1L, TaskStatus.SCHEDULED)).thenReturn(List.of());
		when(recommendationRepository.findAllByTaskIdAndUserIdAndStatus(10L, 1L, RecommendationStatus.PROPOSED))
			.thenReturn(List.of());
		when(recommendationRepository.saveAll(Mockito.anyList())).thenAnswer(invocation -> invocation.getArgument(0));

		RecommendationResponse.Generate response = recommendationService.recommend(1L, 10L);

		assertEquals(expectedCount, response.recommendations().size());
		org.junit.jupiter.api.Assertions.assertTrue(response.recommendations().stream().allMatch(r -> r.recommendedStartAt().isAfter(LocalDateTime.ofInstant(finishedAt, java.time.ZoneId.of("Asia/Seoul")))));
		if (expectedCount == 0) {
			Mockito.verify(recommendationRepository, Mockito.never()).saveAll(Mockito.anyList());
		} else {
			ArgumentCaptor<List<Recommendation>> captor = ArgumentCaptor.forClass(List.class);
			Mockito.verify(recommendationRepository).saveAll(captor.capture());
			assertEquals(List.of(LocalTime.of(10, 0), LocalTime.of(10, 30)), captor.getValue().stream()
				.map(recommendation -> recommendation.getRecommendedStartAt().toLocalTime()).toList());
		}
	}

	@ParameterizedTest
	@CsvSource({
		"2026-05-17T14:59:59Z, 2026-05-17, 2026-05-25, 1",
		"2026-05-17T15:00:00Z, 2026-05-24, 2026-06-01, 2"
	})
	void 서울_자정에도_Calendar_조회와_후보는_동일한_14일_기준을_사용한다(
		Instant instant, LocalDate expectedStartDate, LocalDate expectedEndExclusive, int expectedCandidateCount
	) {
		Clock advancingClock = Mockito.mock(Clock.class);
		when(advancingClock.instant()).thenReturn(instant, instant.plusSeconds(1));
		recommendationService = new RecommendationService(
			recommendationRepository, taskRepository, preferenceRepository, timetableSlotRepository, userReader,
			new RecommendationPolicy(advancingClock), calendarService, advancingClock, Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class), Mockito.mock(jakarta.persistence.EntityManager.class));
		User user = 사용자_생성(1L);
		Task task = Task.create(user, "일요일 과제", TaskCategory.ASSIGNMENT, 60,
			null, DayOfWeek.SUNDAY, null, null, null, null, TaskPriority.LOW, "일요일 추천");
		Preference preference = Preference.create(user, PreferredTimeRange.ANYTIME,
			LocalTime.of(9, 0), LocalTime.of(10, 0), 0, ScheduleDensity.BALANCED, DeadlineTiming.BALANCED);
		when(userReader.readForUpdate(1L)).thenReturn(user);
		when(taskRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(task));
		when(preferenceRepository.findByUserId(1L)).thenReturn(Optional.of(preference));
		when(timetableSlotRepository.findAllByUserIdOrderByDayOfWeekAscStartTimeAsc(1L)).thenReturn(List.of());
		when(taskRepository.findAllByUserIdAndStatus(1L, TaskStatus.SCHEDULED)).thenReturn(List.of());
		when(recommendationRepository.findAllByTaskIdAndUserIdAndStatus(10L, 1L, RecommendationStatus.PROPOSED))
			.thenReturn(List.of());
		when(calendarService.getCalendarBusyBlocksOrEmpty(1L, expectedStartDate.atStartOfDay(),
			expectedEndExclusive.atStartOfDay())).thenReturn(List.of());
		when(recommendationRepository.saveAll(Mockito.anyList())).thenAnswer(invocation -> invocation.getArgument(0));

		recommendationService.recommend(1L, 10L);

		Mockito.verify(calendarService).getCalendarBusyBlocksOrEmpty(1L, expectedStartDate.atStartOfDay(),
			expectedEndExclusive.atStartOfDay());
		ArgumentCaptor<List<Recommendation>> captor = ArgumentCaptor.forClass(List.class);
		Mockito.verify(recommendationRepository).saveAll(captor.capture());
		List<Recommendation> saved = captor.getValue();
		assertEquals(expectedCandidateCount, saved.size());
		assertEquals(LocalDate.of(2026, 5, 24), saved.getFirst().getRecommendedStartAt().toLocalDate());
		if (expectedCandidateCount == 2) {
			assertEquals(LocalDate.of(2026, 5, 31), saved.getLast().getRecommendedStartAt().toLocalDate());
		}
	}

	@Test
	void 새_추천을_생성하기_전에_기존_PROPOSED_추천을_만료한다() {
		User user = 사용자_생성(1L);
		Task task = Task_생성(user);
		Preference preference = Preference.createDefault(user);
		Recommendation existingRecommendation = Recommendation.create(
			user,
			task,
			LocalDateTime.of(2026, 5, 18, 9, 0),
			LocalDateTime.of(2026, 5, 18, 10, 0),
			1,
			70,
			"기존 추천"
		);
		List<CandidateSlot> candidateSlots = List.of(
			new CandidateSlot(
				LocalDateTime.of(2026, 5, 18, 10, 0),
				LocalDateTime.of(2026, 5, 18, 11, 0),
				90,
				"새 추천"
			)
		);

		when(userReader.readForUpdate(1L)).thenReturn(user);
		when(taskRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(task));
		when(preferenceRepository.findByUserId(1L)).thenReturn(Optional.of(preference));
		when(timetableSlotRepository.findAllByUserIdOrderByDayOfWeekAscStartTimeAsc(1L)).thenReturn(List.of());
		when(taskRepository.findAllByUserIdAndStatus(1L, TaskStatus.SCHEDULED)).thenReturn(List.of());
		when(recommendationRepository.findAllByTaskIdAndUserIdAndStatus(10L, 1L, RecommendationStatus.PROPOSED))
			.thenReturn(List.of(existingRecommendation));
		when(recommendationPolicy.generateCandidates(task, preference, List.of(), List.of(), List.of(), NOW)).thenReturn(candidateSlots);
		when(recommendationRepository.saveAll(Mockito.anyList())).thenAnswer(invocation -> invocation.getArgument(0));

		RecommendationResponse.Generate response = recommendationService.recommend(1L, 10L);

		assertEquals(RecommendationStatus.EXPIRED, existingRecommendation.getStatus());
		assertEquals("추천 가능한 시간을 찾았습니다.", response.message());
		assertEquals(1, response.recommendations().size());
		assertEquals(1, response.recommendations().get(0).rank());
		assertEquals(90, response.recommendations().get(0).score());
	}

	@Test
	void 점수가_높은_후보_3개만_추천으로_저장한다() {
		User user = 사용자_생성(1L);
		Task task = Task_생성(user);
		Preference preference = Preference.createDefault(user);
		List<CandidateSlot> candidateSlots = List.of(
			후보_생성(60, 9),
			후보_생성(90, 10),
			후보_생성(70, 11),
			후보_생성(80, 12)
		);

		when(userReader.readForUpdate(1L)).thenReturn(user);
		when(taskRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(task));
		when(preferenceRepository.findByUserId(1L)).thenReturn(Optional.of(preference));
		when(timetableSlotRepository.findAllByUserIdOrderByDayOfWeekAscStartTimeAsc(1L)).thenReturn(List.of());
		when(taskRepository.findAllByUserIdAndStatus(1L, TaskStatus.SCHEDULED)).thenReturn(List.of());
		when(recommendationRepository.findAllByTaskIdAndUserIdAndStatus(10L, 1L, RecommendationStatus.PROPOSED))
			.thenReturn(List.of());
		when(recommendationPolicy.generateCandidates(task, preference, List.of(), List.of(), List.of(), NOW)).thenReturn(candidateSlots);
		when(recommendationRepository.saveAll(Mockito.anyList())).thenAnswer(invocation -> invocation.getArgument(0));

		recommendationService.recommend(1L, 10L);

		ArgumentCaptor<List<Recommendation>> captor = ArgumentCaptor.forClass(List.class);
		Mockito.verify(recommendationRepository).saveAll(captor.capture());
		List<Recommendation> savedRecommendations = captor.getValue();
		assertEquals(3, savedRecommendations.size());
		assertEquals(90, savedRecommendations.get(0).getScore());
		assertEquals(1, savedRecommendations.get(0).getRank());
		assertEquals(80, savedRecommendations.get(1).getScore());
		assertEquals(2, savedRecommendations.get(1).getRank());
		assertEquals(70, savedRecommendations.get(2).getScore());
		assertEquals(3, savedRecommendations.get(2).getRank());
	}

	@Test
	void 사용자_선호가_없으면_기본값을_생성해서_추천에_사용한다() {
		User user = 사용자_생성(1L);
		Task task = Task_생성(user);
		List<CandidateSlot> candidateSlots = List.of(후보_생성(90, 10));

		when(userReader.readForUpdate(1L)).thenReturn(user);
		when(userReader.read(1L)).thenReturn(user);
		when(taskRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(task));
		when(preferenceRepository.findByUserId(1L)).thenReturn(Optional.empty());
		when(preferenceRepository.save(Mockito.any(Preference.class))).thenAnswer(invocation -> invocation.getArgument(0));
		when(timetableSlotRepository.findAllByUserIdOrderByDayOfWeekAscStartTimeAsc(1L)).thenReturn(List.of());
		when(taskRepository.findAllByUserIdAndStatus(1L, TaskStatus.SCHEDULED)).thenReturn(List.of());
		when(recommendationRepository.findAllByTaskIdAndUserIdAndStatus(10L, 1L, RecommendationStatus.PROPOSED))
			.thenReturn(List.of());
		when(recommendationPolicy.generateCandidates(
				Mockito.eq(task),
				Mockito.any(Preference.class),
				Mockito.eq(List.of()),
				Mockito.eq(List.of()),
				Mockito.eq(List.of()),
				Mockito.eq(NOW)
			))
			.thenReturn(candidateSlots);
		when(recommendationRepository.saveAll(Mockito.anyList())).thenAnswer(invocation -> invocation.getArgument(0));

		RecommendationResponse.Generate response = recommendationService.recommend(1L, 10L);

		assertEquals(1, response.recommendations().size());
		assertEquals(90, response.recommendations().get(0).score());
		Mockito.verify(preferenceRepository).save(Mockito.any(Preference.class));
	}

	@Test
	void 추천_후보가_없으면_안내_메시지와_빈_목록을_반환하고_저장하지_않는다() {
		User user = 사용자_생성(1L);
		Task task = Task_생성(user);
		Preference preference = Preference.createDefault(user);

		when(userReader.readForUpdate(1L)).thenReturn(user);
		when(taskRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(task));
		when(preferenceRepository.findByUserId(1L)).thenReturn(Optional.of(preference));
		when(timetableSlotRepository.findAllByUserIdOrderByDayOfWeekAscStartTimeAsc(1L)).thenReturn(List.of());
		when(taskRepository.findAllByUserIdAndStatus(1L, TaskStatus.SCHEDULED)).thenReturn(List.of());
		when(recommendationRepository.findAllByTaskIdAndUserIdAndStatus(10L, 1L, RecommendationStatus.PROPOSED))
			.thenReturn(List.of());
		when(recommendationPolicy.generateCandidates(task, preference, List.of(), List.of(), List.of(), NOW)).thenReturn(List.of());

		RecommendationResponse.Generate response = recommendationService.recommend(1L, 10L);

		assertEquals("추천 가능한 시간이 없습니다. 시간표 또는 선호 시간 범위를 조정해 주세요.", response.message());
		assertEquals(List.of(), response.recommendations());
		Mockito.verify(recommendationRepository, Mockito.never()).saveAll(Mockito.anyList());
	}

	@Test
	void 이미_스케줄된_Task는_추천을_생성할_수_없다() {
		User user = 사용자_생성(1L);
		Task task = Task_생성(user);
		task.schedule(
			LocalDateTime.of(2026, 5, 18, 9, 0),
			LocalDateTime.of(2026, 5, 18, 10, 0)
		);

		when(userReader.readForUpdate(1L)).thenReturn(user);
		when(taskRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(task));

		TaskException exception = assertThrows(
			TaskException.class,
			() -> recommendationService.recommend(1L, 10L)
		);

		assertEquals(ExceptionCode.INVALID_TASK_STATUS_TRANSITION, exception.getExceptionCode());
	}

	@Test
	void 추천_후보를_선택하면_Task가_스케줄되고_나머지_PROPOSED_후보를_거절한다() {
		User user = 사용자_생성(1L);
		Task task = Task_생성(user);
		ReflectionTestUtils.setField(task, "id", 10L);
		Recommendation recommendation = Recommendation.create(
			user,
			task,
			LocalDateTime.of(2026, 5, 18, 9, 0),
			LocalDateTime.of(2026, 5, 18, 10, 0),
			1,
			90,
			"선택할 추천"
		);
		Recommendation otherRecommendation = Recommendation.create(
			user,
			task,
			LocalDateTime.of(2026, 5, 18, 10, 0),
			LocalDateTime.of(2026, 5, 18, 11, 0),
			2,
			80,
			"다른 추천"
		);

		when(recommendationRepository.findByIdAndUserId(100L, 1L)).thenReturn(Optional.of(recommendation));
		when(recommendationRepository.findAllByTaskIdAndUserIdAndStatus(10L, 1L, RecommendationStatus.PROPOSED))
			.thenReturn(List.of(otherRecommendation));
		when(calendarService.isConnected(1L)).thenReturn(true);
		when(calendarService.createEvent(
			Mockito.eq(1L), Mockito.anyString(), Mockito.eq(task.getTitle()), Mockito.eq(task.getDescription()),
			Mockito.eq(LocalDateTime.of(2026, 5, 18, 9, 0)), Mockito.eq(LocalDateTime.of(2026, 5, 18, 10, 0))
		)).thenAnswer(invocation -> invocation.getArgument(1));

		선택_검증_준비(user);
		RecommendationResponse.Read response = recommendationService.select(1L, 100L);

		assertEquals(RecommendationStatus.SYNCED, recommendation.getStatus());
		org.assertj.core.api.Assertions.assertThat(recommendation.getGoogleEventId()).matches("[0-9a-f]{32}");
		assertEquals(TaskStatus.SCHEDULED, task.getStatus());
		assertEquals(RecommendationStatus.REJECTED, otherRecommendation.getStatus());
		assertEquals(RecommendationStatus.SYNCED, response.status());
		assertEquals(LocalDateTime.of(2026, 5, 18, 9, 0), response.recommendedStartAt());
	}

	@Test
	void Google_Calendar가_연동되지_않으면_추천_후보_선택은_실패한다() {
		User user = 사용자_생성(1L);
		Task task = Task_생성(user);
		ReflectionTestUtils.setField(task, "id", 10L);
		Recommendation recommendation = Recommendation.create(
			user,
			task,
			LocalDateTime.of(2026, 5, 18, 9, 0),
			LocalDateTime.of(2026, 5, 18, 10, 0),
			1,
			90,
			"선택할 추천"
		);

		when(recommendationRepository.findByIdAndUserId(100L, 1L)).thenReturn(Optional.of(recommendation));
		when(calendarService.isConnected(1L)).thenReturn(false);

		CalendarException exception = assertThrows(
			CalendarException.class,
			() -> recommendationService.select(1L, 100L)
		);

		assertEquals(ExceptionCode.GOOGLE_CALENDAR_NOT_CONNECTED, exception.getExceptionCode());
		assertEquals(RecommendationStatus.PROPOSED, recommendation.getStatus());
		assertEquals(TaskStatus.UNSCHEDULED, task.getStatus());
	}

	@Test
	void Google_Calendar_Event_생성에_실패하면_추천_후보는_SYNC_FAILED가_된다() {
		User user = 사용자_생성(1L);
		Task task = Task_생성(user);
		ReflectionTestUtils.setField(task, "id", 10L);
		Recommendation recommendation = Recommendation.create(
			user,
			task,
			LocalDateTime.of(2026, 5, 18, 9, 0),
			LocalDateTime.of(2026, 5, 18, 10, 0),
			1,
			90,
			"선택할 추천"
		);

		when(recommendationRepository.findByIdAndUserId(100L, 1L)).thenReturn(Optional.of(recommendation));
		when(recommendationRepository.findAllByTaskIdAndUserIdAndStatus(10L, 1L, RecommendationStatus.PROPOSED))
			.thenReturn(List.of());
		when(calendarService.isConnected(1L)).thenReturn(true);
		when(calendarService.createEvent(
			Mockito.eq(1L), Mockito.anyString(), Mockito.eq(task.getTitle()), Mockito.eq(task.getDescription()),
			Mockito.eq(LocalDateTime.of(2026, 5, 18, 9, 0)), Mockito.eq(LocalDateTime.of(2026, 5, 18, 10, 0))
		)).thenThrow(new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_CREATE_FAILED));

		선택_검증_준비(user);
		RecommendationResponse.Read response = recommendationService.select(1L, 100L);

		assertEquals(RecommendationStatus.SYNC_FAILED, recommendation.getStatus());
		assertEquals(TaskStatus.SCHEDULED, task.getStatus());
		assertEquals(RecommendationStatus.SYNC_FAILED, response.status());
	}

	private void 선택_검증_준비(User user) {
		when(preferenceRepository.findByUserId(1L)).thenReturn(Optional.of(Preference.createDefault(user)));
		when(calendarService.getCalendarBusyBlocks(Mockito.eq(1L), Mockito.any(), Mockito.any())).thenReturn(List.of());
		Mockito.doCallRealMethod().when(recommendationPolicy).isSelectable(
			Mockito.any(), Mockito.any(), Mockito.anyList(), Mockito.anyList(), Mockito.anyList(),
			Mockito.any(), Mockito.any(), Mockito.any());
	}

	private CandidateSlot 후보_생성(int score, int hour) {
		return new CandidateSlot(
			LocalDateTime.of(2026, 5, 18, hour, 0),
			LocalDateTime.of(2026, 5, 18, hour + 1, 0),
			score,
			score + "점 후보"
		);
	}

	private Task Task_생성(User user) {
		return Task.create(
			user,
			"과제",
			TaskCategory.ASSIGNMENT,
			60,
			null,
			DayOfWeek.MONDAY,
			null,
			null,
			null,
			null,
			TaskPriority.HIGH,
			"월요일에 과제할 시간 잡아줘"
		);
	}

	private User 사용자_생성(Long id) {
		User user = new User("Tester", "tester@example.com", "encodedPassword");
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}
}
