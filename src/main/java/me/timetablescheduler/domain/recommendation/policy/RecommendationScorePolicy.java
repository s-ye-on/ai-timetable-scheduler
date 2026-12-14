package me.timetablescheduler.domain.recommendation.policy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import me.timetablescheduler.domain.recommendation.type.RecommendationMatchType;

public record RecommendationScorePolicy(int maximumRawScore, int exactMatchBonus) {

	public BigDecimal fitScore(CandidateSlot candidate) {
		int bonus = candidate.matchType() == RecommendationMatchType.EXACT ? exactMatchBonus : 0;
		return BigDecimal.valueOf((candidate.score() + bonus) * 100L)
			.divide(BigDecimal.valueOf(maximumRawScore + exactMatchBonus), 1, RoundingMode.HALF_UP);
	}
}
