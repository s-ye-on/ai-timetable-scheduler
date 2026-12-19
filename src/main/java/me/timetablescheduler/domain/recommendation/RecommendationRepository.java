package me.timetablescheduler.domain.recommendation;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RecommendationRepository extends JpaRepository<Recommendation, Long> {
	interface CalendarLink {
		String getEventId();
		Long getTaskId();
	}

	@Query("""
		select r.googleEventId as eventId, t.id as taskId
		from Recommendation r join r.task t
		where r.user.id = :userId and t.user.id = :userId and t.status = SCHEDULED
		  and r.googleCalendarId = :calendarId and r.googleEventId in :eventIds
		  and r.status in (SELECTED, SYNCED, SYNC_FAILED, CANCEL_PENDING)
		""")
	List<CalendarLink> findCalendarLinks(Long userId, String calendarId, Collection<String> eventIds);

	boolean existsByUserIdAndStatusIn(Long userId, Collection<RecommendationStatus> statuses);

	List<Recommendation> findAllByUserIdAndPendingRescheduleStartAtIsNotNull(Long userId);

	Optional<Recommendation> findByIdAndUserId(Long id, Long userId);

	List<Recommendation> findAllByTaskIdAndUserId(Long taskId, Long userId);

	List<Recommendation> findAllByUserIdAndTaskIdIn(Long userId, Collection<Long> taskIds);

	List<Recommendation> findAllByTaskIdAndUserIdAndStatusOrderByRankAsc(
		Long taskId,
		Long userId,
		RecommendationStatus status
	);

	List<Recommendation> findAllByTaskIdAndUserIdAndStatus(
		Long taskId,
		Long userId,
		RecommendationStatus status
	);
}
