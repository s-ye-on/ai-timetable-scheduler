package me.timetablescheduler.domain.recommendation.policy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import me.timetablescheduler.domain.recommendation.type.RecommendationMatchType;

public final class CandidateSelection {
	private static final int MAX_RECOMMENDATION_COUNT = 3;

	private CandidateSelection() {}

	/** 원점수순 후보에서 원조건 대표와 변경 내용이 다른 대안을 고른다. */
	public static List<CandidateSlot> selectDiverseCandidates(List<CandidateSlot> sorted) {
		// 분류 정보가 없는 기존 CandidateSlot 호출은 종전 점수순을 유지한다.
		if (sorted.stream().allMatch(candidate -> candidate.matchType() == null)) {
			return sorted.stream().limit(MAX_RECOMMENDATION_COUNT).toList();
		}
		List<CandidateSlot> selected = new ArrayList<>();
		sorted.stream().filter(candidate -> candidate.matchType() == RecommendationMatchType.EXACT)
			.findFirst().ifPresent(selected::add);
		// 같은 요일의 다음 주 후보를 '같은 날짜' 대안으로 오인하지 않는다.
		List<CandidateSlot> sameDate = selected.isEmpty() ? sorted : sorted.stream()
			.filter(candidate -> candidate.startAt().toLocalDate().equals(selected.getFirst().startAt().toLocalDate())).toList();
		if (!selected.isEmpty() && !addRepresentative(sameDate, selected, RecommendationMatchType.TIME_CHANGED)) {
			if (!addRepresentative(sorted, selected, RecommendationMatchType.DATE_CHANGED)) {
				addRepresentative(sorted, selected, RecommendationMatchType.DATE_AND_TIME_CHANGED);
			}
		}
		while (selected.size() < MAX_RECOMMENDATION_COUNT) {
			// 남은 자리는 고정 유형 할당 없이 새 날짜와 실제 시간 차이를 고려한다.
			var next = sorted.stream().filter(candidate -> isDistinctChoice(candidate, selected))
				.min(Comparator.<CandidateSlot>comparingInt(candidate -> selected.stream().anyMatch(existing ->
					existing.startAt().toLocalDate().equals(candidate.startAt().toLocalDate())) ? 1 : 0)
					.thenComparing(Comparator.comparingInt(CandidateSlot::score).reversed())
					.thenComparingInt(candidate -> candidate.matchType() == RecommendationMatchType.DATE_AND_TIME_CHANGED ? 1 : 0)
					.thenComparing(candidate -> candidate.startAt().toLocalDate())
					.thenComparingLong(candidate -> -selected.stream().mapToLong(existing ->
						Math.abs(Duration.between(existing.startAt(), candidate.startAt()).toMinutes())).min().orElse(0)));
			if (next.isEmpty()) break;
			selected.add(next.get());
		}
		// 최종 적합도가 동점이면 기존 원점수와 후보 순서를 유지한다.
		return sorted.stream().filter(selected::contains).toList();
	}

	private static boolean addRepresentative(List<CandidateSlot> sorted, List<CandidateSlot> selected,
		RecommendationMatchType type) {
		// 같은 원점수의 대안에서는 원조건에서 가까운 시각을 대표로 고른다. 최종 정렬은 바꾸지 않는다.
		return sorted.stream().filter(candidate -> candidate.matchType() == type)
			.filter(candidate -> isDistinctChoice(candidate, selected))
			.min(Comparator.comparingInt(CandidateSlot::score).reversed().thenComparingLong(candidate ->
				selected.stream().mapToLong(existing -> Math.abs(Duration.between(
					existing.startAt(), candidate.startAt()).toMinutes())).min().orElse(0)))
			.map(candidate -> {
				selected.add(candidate);
				return true;
			}).orElse(false);
	}

	private static boolean isDistinctChoice(CandidateSlot candidate, List<CandidateSlot> selected) {
		return selected.stream().noneMatch(existing -> candidate.equals(existing)
			|| (candidate.startAt().isBefore(existing.endAt()) && candidate.endAt().isAfter(existing.startAt())));
	}
}
