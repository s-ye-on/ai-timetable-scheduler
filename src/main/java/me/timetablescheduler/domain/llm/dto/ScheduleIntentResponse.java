package me.timetablescheduler.domain.llm.dto;

public record ScheduleIntentResponse(
	ScheduleIntent intent,
	ParsedTaskResponse createTask,
	RescheduleAnalysis reschedule
) {
	public ScheduleIntentResponse(ScheduleIntent intent, ParsedTaskResponse createTask) {
		this(intent, createTask, null);
	}
}
