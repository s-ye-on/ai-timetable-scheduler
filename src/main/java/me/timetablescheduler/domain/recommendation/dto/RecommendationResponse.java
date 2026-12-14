package me.timetablescheduler.domain.recommendation.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import me.timetablescheduler.domain.recommendation.type.RecommendationMatchType;
import java.util.List;

import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;

public sealed interface RecommendationResponse
	permits RecommendationResponse.Generate, RecommendationResponse.Read {
	record Generate(
		String message,
		List<Read> recommendations
	) implements RecommendationResponse {
	}

	record Read(
		Long id,
		Long taskId,
		LocalDateTime recommendedStartAt,
		LocalDateTime recommendedEndAt,
		Integer rank,
		Integer score,
		String reason,
		RecommendationStatus status,
		boolean syncRetryable,
		RecommendationMatchType matchType,
		BigDecimal fitScore,
		LocalDateTime rescheduledStartAt,
		LocalDateTime rescheduledEndAt,
		LocalDateTime pendingRescheduleStartAt,
		String scheduleRevision
	) implements RecommendationResponse {
	}
}
