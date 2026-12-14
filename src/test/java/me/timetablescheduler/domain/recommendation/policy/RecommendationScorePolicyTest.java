package me.timetablescheduler.domain.recommendation.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import me.timetablescheduler.domain.preference.Preference;
import me.timetablescheduler.domain.preference.type.DeadlineTiming;
import me.timetablescheduler.domain.preference.type.ScheduleDensity;
import me.timetablescheduler.domain.recommendation.type.PreferredTimeRange;
import me.timetablescheduler.domain.recommendation.type.RecommendationMatchType;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.domain.task.type.TaskPriority;
import me.timetablescheduler.domain.user.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RecommendationScorePolicyTest {
	private static final LocalDate TODAY = LocalDate.of(2026, 10, 19);
	private final User user = new User("테스터", "test@example.test", "hash");
	private final RecommendationPolicy policy = new RecommendationPolicy(Clock.systemUTC());

	@Test
	void 기본_시간대와_명시한_시각을_구분하고_시간대_없는_대안에는_가점을_주지_않는다() {
		Task task = Task.create(user, "공부", TaskCategory.STUDY, 60, TODAY, null, null, null,
			null, null, TaskPriority.NORMAL, "오늘 19시", false, false, LocalTime.of(19, 0));
		Preference preference = Preference.create(user, PreferredTimeRange.MORNING,
			LocalTime.of(9, 0), LocalTime.of(22, 0), 0, ScheduleDensity.BALANCED, DeadlineTiming.BALANCED);
		var candidates = policy.generateCandidates(task, preference, List.of(), List.of(), List.of(), TODAY.atStartOfDay());

		assertThat(candidates).filteredOn(c -> c.startAt().equals(TODAY.atTime(19, 0)))
			.singleElement().satisfies(c -> assertThat(c.score()).isEqualTo(95));
		assertThat(candidates).filteredOn(c -> c.startAt().equals(TODAY.atTime(10, 0)))
			.singleElement().satisfies(c -> {
				assertThat(c.score()).isEqualTo(65);
				assertThat(c.reason()).doesNotContain("선호 시간대와 일치합니다");
			});
		assertThat(policy.scorePolicyFor(task, preference, TODAY)).isEqualTo(new RecommendationScorePolicy(105, 11));
	}

	@Test
	void 요일만_지정하면_두_주에_걸친_보장_점수와_기본_시간대의_가점_상한을_반영한다() {
		Task task = Task.create(user, "공부", TaskCategory.STUDY, 60, null, DayOfWeek.THURSDAY, null, null,
			null, null, TaskPriority.NORMAL, "목요일", false, false, null);
		Preference preference = Preference.create(user, PreferredTimeRange.EVENING,
			LocalTime.of(9, 0), LocalTime.of(22, 0), 0, ScheduleDensity.BALANCED, DeadlineTiming.BALANCED);
		// 두 번째 목요일의 중요도는 0점이며, 날짜만 지정하면 시간 가점이 보장되지 않는다.
		assertThat(policy.scorePolicyFor(task, preference, TODAY)).isEqualTo(new RecommendationScorePolicy(105, 56));
	}

	@Test
	void 날짜만_지정하면_두_일치_후보의_원점수_차이를_보존하고_다른_날짜보다_높게_평가한다() {
		Task task = Task.create(user, "공부", TaskCategory.STUDY, 60, TODAY, null, null, null,
			null, null, TaskPriority.NORMAL, "오늘 공부", false, false, null);
		var preference = Preference.create(user, PreferredTimeRange.ANYTIME, LocalTime.of(9, 0),
			LocalTime.of(22, 0), 0, ScheduleDensity.BALANCED, DeadlineTiming.BALANCED);
		var busy = new BusyBlock(TODAY.atTime(14, 30), TODAY.atTime(15, 0));
		var tomorrowBusy = new BusyBlock(TODAY.plusDays(1).atTime(12, 30), TODAY.plusDays(1).atTime(13, 0));
		var candidates = policy.generateCandidates(task, preference, List.of(), List.of(),
			List.of(busy, tomorrowBusy), TODAY.atStartOfDay());
		var scores = policy.scorePolicyFor(task, preference, TODAY);

		assertThat(candidates).filteredOn(c -> c.startAt().equals(TODAY.atTime(14, 0)))
			.isEmpty();
		assertThat(candidates).filteredOn(c -> c.startAt().equals(TODAY.atTime(16, 0)))
			.singleElement().satisfies(c -> assertThat(scores.fitScore(c)).isEqualByComparingTo("100.0"));
		assertThat(candidates).filteredOn(c -> c.startAt().equals(TODAY.atTime(9, 0)))
			.singleElement().satisfies(c -> assertThat(scores.fitScore(c)).isEqualByComparingTo("88.4"));
		assertThat(candidates).filteredOn(c -> c.startAt().equals(TODAY.plusDays(1).atTime(14, 0)))
			.singleElement().satisfies(c -> assertThat(scores.fitScore(c)).isEqualByComparingTo("84.9"));
	}

	@ParameterizedTest
	@CsvSource({"BALANCED, LOW, 80", "ASAP, NORMAL, 95", "NEAR_DEADLINE, HIGH, 110"})
	void 허용_기간과_마감만_있으면_일반_추천으로_계산하고_적용할_만점만_사용한다(
		DeadlineTiming timing, TaskPriority priority, int expectedMaximum
	) {
		Task task = Task.create(user, "과제", TaskCategory.ASSIGNMENT, 60, null, null, TODAY, TODAY.plusDays(3),
			null, TODAY.plusDays(3), priority, "이번 주 안에", false, false, null);
		var preference = Preference.create(user, PreferredTimeRange.ANYTIME, LocalTime.of(9, 0),
			LocalTime.of(22, 0), 0, ScheduleDensity.BALANCED, timing);
		assertThat(policy.scorePolicyFor(task, preference, TODAY))
			.isEqualTo(new RecommendationScorePolicy(expectedMaximum, 0));
	}

	@Test
	void 이론_상한과_하한의_극단에서도_반올림_후_정확_일치가_모든_대안보다_높다() {
		var exact = new CandidateSlot(TODAY.atTime(19, 0), TODAY.atTime(20, 0), 50, "일치",
			RecommendationMatchType.EXACT);
		var alternative = new CandidateSlot(TODAY.atTime(20, 0), TODAY.atTime(21, 0), 140, "대안",
			RecommendationMatchType.TIME_CHANGED);
		var scores = new RecommendationScorePolicy(140, 91);
		assertThat(scores.fitScore(exact)).isEqualByComparingTo("61.0");
		assertThat(scores.fitScore(alternative)).isEqualByComparingTo("60.6");
	}
}
