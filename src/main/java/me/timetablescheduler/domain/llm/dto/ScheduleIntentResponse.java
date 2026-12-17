package me.timetablescheduler.domain.llm.dto;

public record ScheduleIntentResponse(
	ScheduleIntent intent,
	ParsedTaskResponse createTask
) {}
