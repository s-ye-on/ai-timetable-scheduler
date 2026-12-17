package me.timetablescheduler.domain.llm.dto;

import java.time.LocalDate;
import java.time.LocalTime;

/** 기존 확정 일정을 찾는 조건과 변경하려는 조건을 분리한 자연어 분석 결과다. */
public record RescheduleAnalysis(
	Target target,
	Change change,
	LocalDate ambiguousDate
) {
	public record Target(String title, LocalDate date, LocalTime startTime) {}

	public record Change(LocalDate date, LocalTime startTime, Integer relativeMinutes) {}
}
