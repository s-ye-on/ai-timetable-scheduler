package me.timetablescheduler.domain.calendar.external;

import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.util.Data;
import com.google.api.client.util.DateTime;
import com.google.api.services.calendar.Calendar;
import com.google.api.services.calendar.model.Event;
import com.google.api.services.calendar.model.EventDateTime;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import me.timetablescheduler.global.exception.CalendarException;
import me.timetablescheduler.global.exception.ExceptionCode;

/** 표시 전용이다. 충돌 검사와 달리 시간을 비워 둔 일정도 포함한다. */
public record GoogleCalendarWeek(String calendarId, List<Occurrence> events) {
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	public record Occurrence(String id, String title, boolean busy, OffsetDateTime startAt,
		OffsetDateTime endAt, LocalDate startDate, LocalDate endDateExclusive) {
		boolean overlaps(LocalDate monday, LocalDate next) {
			if (startDate != null) return startDate.isBefore(next) && endDateExclusive.isAfter(monday);
			return startAt.toLocalDateTime().isBefore(next.atStartOfDay())
				&& endAt.toLocalDateTime().isAfter(monday.atStartOfDay());
		}
	}

	static GoogleCalendarWeek read(Calendar calendar, LocalDate monday) {
		try {
			var primary = calendar.calendars().get("primary").setFields("id,timeZone").execute();
			if (primary == null || missing(primary.getId()) || "primary".equals(primary.getId())
				|| missing(primary.getTimeZone())) {
				throw unavailable();
			}
			ZoneId zone = ZoneId.of(primary.getTimeZone());
			LocalDate next = monday.plusWeeks(1);
			// Google은 종일 일정을 캘린더 시간대로 필터링한다. 두 경계를 모두 조회하고 종류별로 자른다.
			DateTime min = new DateTime(Math.min(midnight(monday, zone), midnight(monday, SEOUL)), 0);
			DateTime max = new DateTime(Math.max(midnight(next, zone), midnight(next, SEOUL)), 0);
			var events = new ArrayList<Occurrence>();
			var seen = new HashSet<String>();
			var tokens = new HashSet<String>();
			String token = null;
			do {
				var page = calendar.events().list(primary.getId())
					.setTimeMin(min).setTimeMax(max).setSingleEvents(true).setShowDeleted(false)
					.setFields("nextPageToken,items(id,summary,status,transparency,start,end)")
					.setPageToken(token).execute();
				if (page == null || Data.isNull(page)) throw unavailable();
				if (page.getItems() != null) {
					for (Event event : page.getItems()) {
						if (event == null || Data.isNull(event)) throw unavailable();
						if ("cancelled".equals(event.getStatus())) continue;
						Occurrence item = occurrence(event);
						if (item.overlaps(monday, next) && seen.add(item.id())) events.add(item);
					}
				}
				token = page.getNextPageToken();
				if (token != null && (missing(token) || !tokens.add(token))) throw unavailable();
			} while (token != null);
			return new GoogleCalendarWeek(primary.getId(), List.copyOf(events));
		} catch (GoogleJsonResponseException e) {
			if (e.getStatusCode() == 401 || (e.getStatusCode() == 403 && e.getDetails() != null
				&& e.getDetails().getErrors() != null && e.getDetails().getErrors().stream()
					.anyMatch(error -> "insufficientPermissions".equals(error.getReason())))) {
				throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_REAUTH_REQUIRED);
			}
			throw unavailable();
		} catch (IOException | DateTimeException | IllegalArgumentException e) {
			throw unavailable();
		}
	}

	private static long midnight(LocalDate date, ZoneId zone) {
		return date.atStartOfDay(zone).toInstant().toEpochMilli();
	}

	private static Occurrence occurrence(Event event) {
		if (missing(event.getId())) throw unavailable();
		String title = missing(event.getSummary()) ? "Google 일정" : event.getSummary();
		boolean busy = !"transparent".equals(event.getTransparency());
		DateTime start = time(event.getStart());
		DateTime end = time(event.getEnd());
		if (start.isDateOnly() != end.isDateOnly() || start.getValue() >= end.getValue()) throw unavailable();
		if (start.isDateOnly()) {
			return new Occurrence(event.getId(), title, busy, null, null,
				LocalDate.parse(start.toStringRfc3339()), LocalDate.parse(end.toStringRfc3339()));
		}
		return new Occurrence(event.getId(), title, busy, seoul(start), seoul(end), null, null);
	}

	private static DateTime time(EventDateTime value) {
		if (value == null || Data.isNull(value)) throw unavailable();
		DateTime time = value.getDateTime();
		DateTime date = value.getDate();
		if (time != null && !Data.isNull(time) && !time.isDateOnly() && date == null) return time;
		if (date != null && !Data.isNull(date) && date.isDateOnly() && time == null) return date;
		throw unavailable();
	}

	private static OffsetDateTime seoul(DateTime time) {
		return Instant.ofEpochMilli(time.getValue()).atZone(SEOUL).toOffsetDateTime();
	}

	private static boolean missing(String value) {
		return value == null || value.isBlank();
	}

	private static CalendarException unavailable() {
		return new CalendarException(ExceptionCode.GOOGLE_CALENDAR_LIST_FAILED);
	}
}
