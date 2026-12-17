package me.timetablescheduler.domain.task.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;
import me.timetablescheduler.domain.llm.dto.ScheduleIntent;
import me.timetablescheduler.domain.recommendation.type.PreferredTimeRange;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.domain.task.type.TaskPriority;

public sealed interface TaskRequest
	permits TaskRequest.NaturalLanguage,
	TaskRequest.NaturalLanguageSubmit,
	TaskRequest.Update {

	record NaturalLanguage(
		@NotBlank
		@Size(max = 500, message = "자연어 입력은 500자를 넘어갈 수 없습니다.")
		String message,
		@Digits(integer = 10, fraction = 0)
		@Max(Integer.MAX_VALUE)
		@Min(1)
		BigDecimal durationOverrideMinutes
	) implements TaskRequest {
		public NaturalLanguage(String message) {
			this(message, null);
		}

		public Integer selectedMinutes() {
			return durationOverrideMinutes == null ? null : durationOverrideMinutes.intValueExact();
		}
	}

	record NaturalLanguageSubmit(
		@NotBlank
		@Size(max = 500, message = "자연어 입력은 500자를 넘어갈 수 없습니다.")
		String message,
		@Digits(integer = 10, fraction = 0)
		@Max(Integer.MAX_VALUE)
		@Min(1)
		BigDecimal durationOverrideMinutes,
		@Pattern(regexp = "CREATE")
		String requestedOperation
	) implements TaskRequest {
		public Integer selectedMinutes() {
			return durationOverrideMinutes == null ? null : durationOverrideMinutes.intValueExact();
		}

		public ScheduleIntent requestedIntent() {
			return requestedOperation == null ? null : ScheduleIntent.CREATE;
		}
	}

	record Update(
		@NotBlank(message = "할 일 제목은 필수입니다.")
		@Size(max = 100, message = "할 일 제목은 100자를 넘어갈 수 없습니다.")
		String title,

		@NotNull(message = "할 일 카테고리는 필수입니다.")
		TaskCategory category,

		@NotNull(message = "할 일 소요 시간은 필수입니다.")
		Integer durationMinutes,

		LocalDate preferredDate,

		DayOfWeek preferredDayOfWeek,

		LocalDate preferredStartDate,

		LocalDate preferredEndDate,

		PreferredTimeRange preferredTimeRange,

		Boolean dateRequired,

		Boolean timeRequired,

		LocalTime preferredStartTime,

		Boolean clearPreferredStartTime,

		LocalDate deadline,

		@NotNull(message = "할 일 우선순위는 필수입니다.")
		TaskPriority priority,

		@Size(max = 500, message = "할 일 설명은 500자를 넘어갈 수 없습니다.")
		String description,

		@Size(max = 7)
		Set<@NotNull DayOfWeek> excludedDaysOfWeek,

		Set<@NotNull LocalDate> excludedDates
	) implements TaskRequest {
		public Update(
			String title, TaskCategory category, Integer durationMinutes, LocalDate preferredDate,
			DayOfWeek preferredDayOfWeek, LocalDate preferredStartDate, LocalDate preferredEndDate,
			PreferredTimeRange preferredTimeRange, Boolean dateRequired, Boolean timeRequired,
			LocalTime preferredStartTime, Boolean clearPreferredStartTime, LocalDate deadline,
			TaskPriority priority, String description, Set<DayOfWeek> excludedDaysOfWeek
		) {
			this(title, category, durationMinutes, preferredDate, preferredDayOfWeek, preferredStartDate,
				preferredEndDate, preferredTimeRange, dateRequired, timeRequired, preferredStartTime,
				clearPreferredStartTime, deadline, priority, description, excludedDaysOfWeek, null);
		}

		public Update(
			String title, TaskCategory category, Integer durationMinutes, LocalDate preferredDate,
			DayOfWeek preferredDayOfWeek, LocalDate preferredStartDate, LocalDate preferredEndDate,
			PreferredTimeRange preferredTimeRange, Boolean dateRequired, Boolean timeRequired,
			LocalTime preferredStartTime, Boolean clearPreferredStartTime, LocalDate deadline,
			TaskPriority priority, String description
		) {
			this(title, category, durationMinutes, preferredDate, preferredDayOfWeek, preferredStartDate,
				preferredEndDate, preferredTimeRange, dateRequired, timeRequired, preferredStartTime,
				clearPreferredStartTime, deadline, priority, description, null);
		}

		public Update(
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
			String description
		) {
			this(
				title,
				category,
				durationMinutes,
				preferredDate,
				preferredDayOfWeek,
				preferredStartDate,
				preferredEndDate,
				preferredTimeRange,
				null,
				null,
				null,
				false,
				deadline,
				priority,
				description
			);
		}
	}
}
