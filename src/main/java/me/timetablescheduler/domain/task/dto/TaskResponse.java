package me.timetablescheduler.domain.task.dto;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Set;
import me.timetablescheduler.domain.llm.dto.RescheduleAnalysis;
import me.timetablescheduler.domain.llm.dto.ScheduleIntent;
import me.timetablescheduler.domain.recommendation.type.PreferredTimeRange;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.domain.task.type.TaskPriority;
import me.timetablescheduler.domain.task.type.TaskStatus;

public sealed interface TaskResponse permits TaskResponse.Create, TaskResponse.Read {

	sealed interface NaturalLanguageSubmit permits NaturalLanguageSubmit.Created, NaturalLanguageSubmit.Guidance,
		NaturalLanguageSubmit.Reschedule {
		record Created(String kind, Create task) implements NaturalLanguageSubmit {
			public Created(Create task) {
				this("CREATED", task);
			}
		}

		record Guidance(ScheduleIntent kind) implements NaturalLanguageSubmit {}

		record Reschedule(ScheduleIntent kind, RescheduleAnalysis reschedule) implements NaturalLanguageSubmit {
			public Reschedule(RescheduleAnalysis reschedule) {
				this(ScheduleIntent.RESCHEDULE, reschedule);
			}
		}
	}

	record Create(
		Long id,
		String title,
		TaskCategory category,
		Integer durationMinutes,
		LocalDate preferredDate,
		DayOfWeek preferredDayOfWeek,
		LocalDate preferredStartDate,
		LocalDate preferredEndDate,
		PreferredTimeRange preferredTimeRange,
		LocalDate deadline,
		TaskPriority priority,
		String description,
		Boolean dateRequired,
		Boolean timeRequired,
		LocalTime preferredStartTime,
		TaskStatus status,
		Set<DayOfWeek> excludedDaysOfWeek,
		Set<LocalDate> excludedDates
	) implements TaskResponse {
		public Create(
			Long id,
			String title,
			TaskCategory category,
			Integer durationMinutes,
			LocalDate preferredDate,
			DayOfWeek preferredDayOfWeek,
			LocalDate preferredStartDate,
			LocalDate preferredEndDate,
			PreferredTimeRange preferredTimeRange,
			LocalDate deadline,
			TaskPriority priority,
			String description,
			TaskStatus status
		) {
			this(id, title, category, durationMinutes, preferredDate, preferredDayOfWeek, preferredStartDate,
				preferredEndDate, preferredTimeRange, deadline, priority, description, null, null, null, status, Set.of(), Set.of());
		}
	}

	record Read(
		Long id,
		String title,
		TaskCategory category,
		Integer durationMinutes,
		LocalDate preferredDate,
		DayOfWeek preferredDayOfWeek,
		LocalDate preferredStartDate,
		LocalDate preferredEndDate,
		PreferredTimeRange preferredTimeRange,
		LocalDate deadline,
		TaskPriority priority,
		String description,
		Boolean dateRequired,
		Boolean timeRequired,
		LocalTime preferredStartTime,
		LocalDateTime scheduledStartAt,
		LocalDateTime scheduledEndAt,
		TaskStatus status,
		Set<DayOfWeek> excludedDaysOfWeek,
		Set<LocalDate> excludedDates
	) implements TaskResponse {
		public Read(
			Long id,
			String title,
			TaskCategory category,
			Integer durationMinutes,
			LocalDate preferredDate,
			DayOfWeek preferredDayOfWeek,
			LocalDate preferredStartDate,
			LocalDate preferredEndDate,
			PreferredTimeRange preferredTimeRange,
			LocalDate deadline,
			TaskPriority priority,
			String description,
			LocalDateTime scheduledStartAt,
			LocalDateTime scheduledEndAt,
			TaskStatus status
		) {
			this(id, title, category, durationMinutes, preferredDate, preferredDayOfWeek, preferredStartDate,
				preferredEndDate, preferredTimeRange, deadline, priority, description, null, null, null,
				scheduledStartAt, scheduledEndAt, status, Set.of(), Set.of());
		}
	}
}
