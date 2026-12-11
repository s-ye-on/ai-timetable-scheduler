package me.timetablescheduler.domain.llm.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import me.timetablescheduler.domain.recommendation.type.PreferredTimeRange;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.domain.task.type.TaskPriority;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

public record ParsedTaskResponse(
	String title,
	TaskCategory category,
	Integer durationMinutes,
	LocalDate preferredDate,
	DayOfWeek preferredDayOfWeek,
	DateRange preferredDateRange,
	PreferredTimeRange preferredTimeRange,
	LocalDate deadline,
	TaskPriority priority,
	String description,
	Boolean dateRequired,
	Boolean timeRequired,
	LocalTime preferredStartTime,
	String clarificationReason,
	RelativeStartMode relativeStartMode,
	Integer startOffsetMinutes,
	Set<DayOfWeek> excludedDaysOfWeek,
	List<ScopedExclusion> scopedExclusions,
	@JsonIgnore Set<LocalDate> excludedDates
) {
	public ParsedTaskResponse {
		excludedDaysOfWeek = excludedDaysOfWeek == null ? Set.of() : Set.copyOf(excludedDaysOfWeek);
		scopedExclusions = scopedExclusions == null ? List.of() : List.copyOf(scopedExclusions);
		excludedDates = excludedDates == null ? Set.of() : Set.copyOf(excludedDates);
	}

	public ParsedTaskResponse withExcludedDates(Set<LocalDate> dates) {
		return new ParsedTaskResponse(title, category, durationMinutes, preferredDate, preferredDayOfWeek,
			preferredDateRange, preferredTimeRange, deadline, priority, description, dateRequired, timeRequired,
			preferredStartTime, clarificationReason, relativeStartMode, startOffsetMinutes,
			excludedDaysOfWeek, scopedExclusions, dates);
	}

	public ParsedTaskResponse(String title, TaskCategory category, Integer durationMinutes,
		LocalDate preferredDate, DayOfWeek preferredDayOfWeek, DateRange preferredDateRange,
		PreferredTimeRange preferredTimeRange, LocalDate deadline, TaskPriority priority, String description,
		Boolean dateRequired, Boolean timeRequired, LocalTime preferredStartTime, String clarificationReason,
		RelativeStartMode relativeStartMode, Integer startOffsetMinutes, Set<DayOfWeek> excludedDaysOfWeek) {
		this(title, category, durationMinutes, preferredDate, preferredDayOfWeek, preferredDateRange,
			preferredTimeRange, deadline, priority, description, dateRequired, timeRequired,
			preferredStartTime, clarificationReason, relativeStartMode, startOffsetMinutes,
			excludedDaysOfWeek, List.of(), Set.of());
	}

	public ParsedTaskResponse(String title, TaskCategory category, Integer durationMinutes,
		LocalDate preferredDate, DayOfWeek preferredDayOfWeek, DateRange preferredDateRange,
		PreferredTimeRange preferredTimeRange, LocalDate deadline, TaskPriority priority, String description,
		Boolean dateRequired, Boolean timeRequired, LocalTime preferredStartTime, String clarificationReason,
		RelativeStartMode relativeStartMode, Integer startOffsetMinutes) {
		this(title, category, durationMinutes, preferredDate, preferredDayOfWeek, preferredDateRange,
			preferredTimeRange, deadline, priority, description, dateRequired, timeRequired,
			preferredStartTime, clarificationReason, relativeStartMode, startOffsetMinutes, Set.of());
	}

	public ParsedTaskResponse(String title, TaskCategory category, Integer durationMinutes,
		LocalDate preferredDate, DayOfWeek preferredDayOfWeek, DateRange preferredDateRange,
		PreferredTimeRange preferredTimeRange, LocalDate deadline, TaskPriority priority, String description,
		Boolean dateRequired, Boolean timeRequired, LocalTime preferredStartTime, String clarificationReason) {
		this(title, category, durationMinutes, preferredDate, preferredDayOfWeek, preferredDateRange,
			preferredTimeRange, deadline, priority, description, dateRequired, timeRequired,
			preferredStartTime, clarificationReason, null, null);
	}

	public ParsedTaskResponse(
		String title,
		TaskCategory category,
		Integer durationMinutes,
		LocalDate preferredDate,
		DayOfWeek preferredDayOfWeek,
		DateRange preferredDateRange,
		PreferredTimeRange preferredTimeRange,
		LocalDate deadline,
		TaskPriority priority,
		String description
	) {
		this(title, category, durationMinutes, preferredDate, preferredDayOfWeek, preferredDateRange,
			preferredTimeRange, deadline, priority, description, false, false, null, null);
	}
}
