package me.timetablescheduler.domain.calendar.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import me.timetablescheduler.domain.calendar.external.GoogleCalendarWeek.Occurrence;

public record CalendarWeekResponse(LocalDate weekStart, List<Item> items) {
	public enum Kind { TIMED, ALL_DAY }

	public record Item(String key, String title, Kind kind, boolean busy, Long linkedTaskId,
		OffsetDateTime startAt, OffsetDateTime endAt, LocalDate startDate, LocalDate endDateExclusive) {}

	public static CalendarWeekResponse from(LocalDate monday, List<Occurrence> events, Map<String, Long> links) {
		List<Item> items = new ArrayList<>();
		for (Occurrence event : events) {
			// 화면 안에서만 쓰는 키로 실제 Google 계정·이벤트 식별자를 대체한다.
			items.add(new Item("g" + items.size(), event.title(), event.startDate() == null ? Kind.TIMED : Kind.ALL_DAY,
				event.busy(), links.get(event.id()), event.startAt(), event.endAt(), event.startDate(), event.endDateExclusive()));
		}
		return new CalendarWeekResponse(monday, items);
	}
}
