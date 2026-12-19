package me.timetablescheduler.domain.calendar.external;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.googleapis.auth.oauth2.GoogleCredential;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.DateTime;
import com.google.api.client.util.Data;
import com.google.api.services.calendar.Calendar;
import com.google.api.services.calendar.model.Event;
import com.google.api.services.calendar.model.EventDateTime;
import com.google.api.services.calendar.model.FreeBusyCalendar;
import com.google.api.services.calendar.model.FreeBusyRequest;
import com.google.api.services.calendar.model.FreeBusyRequestItem;
import com.google.api.services.calendar.model.FreeBusyResponse;
import com.google.api.services.calendar.model.TimePeriod;
import me.timetablescheduler.domain.recommendation.policy.BusyBlock;
import me.timetablescheduler.global.exception.CalendarException;
import me.timetablescheduler.global.exception.ExceptionCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class GoogleCalendarClient {

	private static final String SYNC_ID_KEY = "timetableSchedulerSyncId";
	private static final String RESCHEDULE_FENCE_KEY = "timetableSchedulerRescheduleFence";
	private static final String MOVABLE_EVENT_FIELDS =
		"id,status,etag,eventType,attendees(responseStatus),recurrence,recurringEventId,endTimeUnspecified,transparency,"
			+ "start,end,extendedProperties(private)";
	private static final Pattern GOOGLE_EVENT_ID_PATTERN = Pattern.compile("[0-9a-v]{5,1024}");

	private final GoogleCalendarProperties properties;
	private final HttpTransport httpTransport;

	@Autowired
	public GoogleCalendarClient(GoogleCalendarProperties properties) {
		this(properties, new NetHttpTransport());
	}

	GoogleCalendarClient(GoogleCalendarProperties properties, HttpTransport httpTransport) {
		this.properties = properties;
		this.httpTransport = httpTransport;
	}

	public List<BusyBlock> getBusyBlocks(
		String accessToken,
		String calendarId,
		LocalDateTime startAt,
		LocalDateTime endAt
	) {
		try {
			FreeBusyRequest request = new FreeBusyRequest()
				.setTimeMin(toGoogleDateTime(startAt))
				.setTimeMax(toGoogleDateTime(endAt))
				.setTimeZone(properties.timeZone())
				.setItems(List.of(new FreeBusyRequestItem().setId(calendarId)));

			FreeBusyResponse response = createCalendar(accessToken)
				.freebusy()
				.query(request)
				.execute();

			if (response == null || response.getCalendars() == null) {
				throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_FREE_BUSY_FAILED);
			}

			FreeBusyCalendar freeBusyCalendar = response.getCalendars().get(calendarId);
			if (freeBusyCalendar == null || Data.isNull(freeBusyCalendar)
				|| (freeBusyCalendar.getErrors() != null && !freeBusyCalendar.getErrors().isEmpty())) {
				throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_FREE_BUSY_FAILED);
			}

			// Java SDK 계약상 busy는 일정이 없으면 null일 수 있다.
			if (freeBusyCalendar.getBusy() == null) {
				return List.of();
			}

			return freeBusyCalendar.getBusy()
				.stream()
				.map(this::toBusyBlock)
				.toList();
		} catch (IOException | IllegalArgumentException e) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_FREE_BUSY_FAILED);
		}
	}

	public String createEvent(
		String accessToken,
		String calendarId,
		String eventId,
		String title,
		String description,
		LocalDateTime startAt,
		LocalDateTime endAt
	) {
		if (!isValidGoogleEventId(eventId)) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_CREATE_FAILED);
		}

		try {
			Event event = new Event()
				.setId(eventId)
				.setSummary(title)
				.setDescription(normalizeText(description))
				.setStart(toEventDateTime(startAt))
				.setEnd(toEventDateTime(endAt))
				.setExtendedProperties(new Event.ExtendedProperties()
					.setPrivate(Map.of(SYNC_ID_KEY, eventId)));

			Event created = createCalendar(accessToken)
				.events()
				.insert(calendarId, event)
				.execute();

			if (!matchesExpectedEvent(created, eventId, title, description, startAt, endAt)) {
				throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_MISMATCH);
			}

			return eventId;
		} catch (IOException e) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_CREATE_FAILED);
		}
	}

	public boolean hasMatchingEvent(
		String accessToken,
		String calendarId,
		String eventId,
		String title,
		String description,
		LocalDateTime startAt,
		LocalDateTime endAt
	) {
		if (!isValidGoogleEventId(eventId)) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_LOOKUP_FAILED);
		}

		try {
			Event event = createCalendar(accessToken)
				.events()
				.get(calendarId, eventId)
				.execute();

			if (event == null || Data.isNull(event)) {
				throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_LOOKUP_FAILED);
			}
			if (!matchesExpectedEvent(event, eventId, title, description, startAt, endAt)) {
				throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_MISMATCH);
			}

			return true;
		} catch (GoogleJsonResponseException e) {
			if (e.getStatusCode() == 404) {
				return false;
			}
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_LOOKUP_FAILED);
		} catch (IOException e) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_LOOKUP_FAILED);
		}
	}

	public GoogleCalendarWeek readPrimaryWeek(String accessToken, LocalDate monday) {
		return GoogleCalendarWeek.read(createCalendar(accessToken), monday);
	}

	private Calendar createCalendar(String accessToken) {
		GoogleCredential credential = new GoogleCredential().setAccessToken(accessToken);

		return new Calendar.Builder(
			httpTransport,
			GsonFactory.getDefaultInstance(),
			request -> {
				credential.initialize(request);
				request.setLoggingEnabled(false);
				request.setCurlLoggingEnabled(false);
			}
		)
			.setApplicationName(properties.applicationName())
			.build();
	}

	private EventDateTime toEventDateTime(LocalDateTime dateTime) {
		return new EventDateTime()
			.setDateTime(toGoogleDateTime(dateTime))
			.setTimeZone(properties.timeZone());
	}

	private DateTime toGoogleDateTime(LocalDateTime dateTime) {
		return new DateTime(dateTime
			.atZone(zoneId())
			.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
	}

	private BusyBlock toBusyBlock(TimePeriod timePeriod) {
		if (timePeriod == null || timePeriod.getStart() == null || timePeriod.getEnd() == null
			|| Data.isNull(timePeriod.getStart()) || Data.isNull(timePeriod.getEnd())
			|| timePeriod.getStart().isDateOnly() || timePeriod.getEnd().isDateOnly()
			|| timePeriod.getStart().getValue() >= timePeriod.getEnd().getValue()) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_FREE_BUSY_FAILED);
		}

		return new BusyBlock(
			toLocalDateTime(timePeriod.getStart()),
			toLocalDateTime(timePeriod.getEnd())
		);
	}

	private LocalDateTime toLocalDateTime(DateTime dateTime) {
		return Instant.ofEpochMilli(dateTime.getValue())
			.atZone(zoneId())
			.toLocalDateTime();
	}

	private ZoneId zoneId() {
		return ZoneId.of(properties.timeZone());
	}

	private boolean matchesExpectedEvent(
		Event event,
		String eventId,
		String title,
		String description,
		LocalDateTime startAt,
		LocalDateTime endAt
	) {
		return event != null
			&& !Data.isNull(event)
			&& eventId.equals(event.getId())
			&& (event.getStatus() == null || "confirmed".equals(event.getStatus()))
			&& matchesSyncId(event, eventId)
			&& Objects.equals(title, event.getSummary())
			&& Objects.equals(normalizeText(description), normalizeText(event.getDescription()))
			&& matchesDateTime(event.getStart(), startAt)
			&& matchesDateTime(event.getEnd(), endAt)
			&& (event.getRecurrence() == null || event.getRecurrence().isEmpty())
			&& event.getRecurringEventId() == null
			&& !Boolean.TRUE.equals(event.getEndTimeUnspecified())
			&& !"transparent".equals(event.getTransparency());
	}

	private boolean matchesSyncId(Event event, String eventId) {
		if (event.getExtendedProperties() == null || Data.isNull(event.getExtendedProperties())) {
			return false;
		}

		Map<String, String> privateProperties = event.getExtendedProperties().getPrivate();
		return privateProperties != null && eventId.equals(privateProperties.get(SYNC_ID_KEY));
	}

	public String resolvePrimaryCalendarId(String accessToken) {
		try {
			var primary = createCalendar(accessToken).calendars().get("primary").execute();
			String id = primary == null ? null : primary.getId();
			if (id != null && !id.isBlank() && id.length() <= 255 && !"primary".equals(id)) {
				return id;
			}
		} catch (IOException e) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_LOOKUP_FAILED);
		}
		throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_LOOKUP_FAILED);
	}

	public record EventTiming(LocalDateTime startAt, LocalDateTime endAt, String etag) {
		public boolean matches(LocalDateTime start, LocalDateTime end) {
			return startAt.equals(start) && endAt.equals(end);
		}
	}

	public EventTiming readMovableEvent(String accessToken, String calendarId, String eventId) {
		if (!isValidGoogleEventId(eventId) || !resolvePrimaryCalendarId(accessToken).equals(calendarId)) {
			throw new CalendarException(ExceptionCode.TASK_RESCHEDULE_ACCOUNT_MISMATCH);
		}
		try {
			Event event = createCalendar(accessToken).events().get(calendarId, eventId).setFields(MOVABLE_EVENT_FIELDS).execute();
			return movableTiming(event, eventId);
		} catch (IOException e) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_LOOKUP_FAILED);
		}
	}

	public EventTiming changeEventTime(String accessToken, String calendarId, String eventId, String etag,
		LocalDateTime startAt, LocalDateTime endAt) {
		try {
			var request = createCalendar(accessToken).events().patch(calendarId, eventId,
				new Event().setStart(toEventDateTime(startAt)).setEnd(toEventDateTime(endAt))).setFields(MOVABLE_EVENT_FIELDS);
			request.getRequestHeaders().setIfMatch(etag);
			return movableTiming(request.execute(), eventId);
		} catch (IOException e) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_RESCHEDULE_UNCONFIRMED);
		}
	}

	public EventTiming keepEventTime(String accessToken, String calendarId, String eventId, String etag, String revision) {
		try {
			var events = createCalendar(accessToken).events();
			Event event = events.get(calendarId, eventId).setFields(MOVABLE_EVENT_FIELDS).execute();
			EventTiming before = movableTiming(event, eventId);
			if (!etag.equals(before.etag())) {
				return before;
			}

			var properties = new HashMap<>(event.getExtendedProperties().getPrivate());
			// Bump the remote revision so even a delayed write using the old ETag can no longer move the event.
			properties.put(RESCHEDULE_FENCE_KEY, revision);
			var request = events.patch(calendarId, eventId,
				new Event().setExtendedProperties(new Event.ExtendedProperties().setPrivate(properties))).setFields(MOVABLE_EVENT_FIELDS);
			request.getRequestHeaders().setIfMatch(etag);
			return movableTiming(request.execute(), eventId);
		} catch (IOException e) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_RESCHEDULE_UNCONFIRMED);
		}
	}

	public List<BusyBlock> getBusyBlocksExceptEvent(String accessToken, String calendarId, String eventId,
		LocalDateTime startAt, LocalDateTime endAt) {
		var busy = new ArrayList<BusyBlock>();
		var pageTokens = new HashSet<String>();
		var calendar = createCalendar(accessToken);
		String pageToken = null;
		try {
			do {
				var page = calendar.events().list(calendarId)
					.setTimeMin(toGoogleDateTime(startAt))
					.setTimeMax(toGoogleDateTime(endAt))
					.setSingleEvents(true)
					.setFields("timeZone,nextPageToken,items(id,status,transparency,start,end)")
					.setPageToken(pageToken)
					.execute();
				if (page == null || Data.isNull(page)) {
					throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_FREE_BUSY_FAILED);
				}
				if (page.getItems() != null) {
					for (Event event : page.getItems()) {
						if (eventId.equals(event.getId()) || "cancelled".equals(event.getStatus())
							|| "transparent".equals(event.getTransparency())) {
							continue;
						}
						busy.add(new BusyBlock(eventLocalTime(event.getStart(), page.getTimeZone()),
							eventLocalTime(event.getEnd(), page.getTimeZone())));
					}
				}
				pageToken = page.getNextPageToken();
				if (pageToken != null && !pageTokens.add(pageToken)) {
					throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_FREE_BUSY_FAILED);
				}
			} while (pageToken != null);
			return busy;
		} catch (IOException | IllegalArgumentException | java.time.DateTimeException e) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_FREE_BUSY_FAILED);
		}
	}

	private LocalDateTime eventLocalTime(EventDateTime value, String calendarZone) {
		if (value == null || Data.isNull(value)) {
			throw new IllegalArgumentException("Calendar event time is missing");
		}
		if (value.getDateTime() != null && !Data.isNull(value.getDateTime()) && !value.getDateTime().isDateOnly()) {
			return toLocalDateTime(value.getDateTime());
		}
		if (value.getDate() != null && !Data.isNull(value.getDate()) && value.getDate().isDateOnly()
			&& calendarZone != null && !calendarZone.isBlank()) {
			return LocalDate.parse(value.getDate().toStringRfc3339()).atStartOfDay(ZoneId.of(calendarZone))
				.withZoneSameInstant(zoneId()).toLocalDateTime();
		}
		throw new IllegalArgumentException("Calendar event time is invalid");
	}

	private EventTiming movableTiming(Event event, String eventId) {
		if (event == null || Data.isNull(event) || !eventId.equals(event.getId())
			|| !matchesSyncId(event, eventId)
			|| !"confirmed".equals(event.getStatus())
			|| (event.getEventType() != null && !"default".equals(event.getEventType()))
			|| (event.getAttendees() != null && !event.getAttendees().isEmpty())
			|| (event.getRecurrence() != null && !event.getRecurrence().isEmpty())
			|| event.getRecurringEventId() != null || Boolean.TRUE.equals(event.getEndTimeUnspecified())
			|| "transparent".equals(event.getTransparency())
			|| event.getEtag() == null || event.getEtag().isBlank() || event.getEtag().length() > 255) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_MISMATCH);
		}
		try {
			return new EventTiming(eventLocalTime(event.getStart(), null), eventLocalTime(event.getEnd(), null), event.getEtag());
		} catch (IllegalArgumentException e) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_MISMATCH);
		}
	}

	public void deleteAppEvent(String accessToken, String calendarId, String eventId) {
		if (!isValidGoogleEventId(eventId)) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_MISMATCH);
		}
		if (!resolvePrimaryCalendarId(accessToken).equals(calendarId)) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_CANCELLATION_ACCOUNT_MISMATCH);
		}

		Calendar calendar = createCalendar(accessToken);
		try {
			Event event = calendar.events().get(calendarId, eventId).execute();
			if (event == null || Data.isNull(event) || !eventId.equals(event.getId())) {
				throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_CANCELLATION_UNCONFIRMED);
			}
			if ("cancelled".equals(event.getStatus())) {
				return;
			}
			if (!matchesSyncId(event, eventId) || (event.getAttendees() != null && !event.getAttendees().isEmpty())
				|| (event.getRecurrence() != null && !event.getRecurrence().isEmpty())
				|| event.getRecurringEventId() != null || event.getEtag() == null || event.getEtag().isBlank()) {
				throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_MISMATCH);
			}
			var deletion = calendar.events().delete(calendarId, eventId);
			deletion.getRequestHeaders().setIfMatch(event.getEtag());
			deletion.execute();
		} catch (GoogleJsonResponseException e) {
			if (e.getStatusCode() == 404 || isAlreadyDeleted(e)) {
				if (resolvePrimaryCalendarId(accessToken).equals(calendarId)) {
					return;
				}
			}
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_CANCELLATION_UNCONFIRMED);
		} catch (IOException e) {
			throw new CalendarException(ExceptionCode.GOOGLE_CALENDAR_CANCELLATION_UNCONFIRMED);
		}
	}

	private boolean isAlreadyDeleted(GoogleJsonResponseException error) {
		return error.getStatusCode() == 410 && error.getDetails() != null
			&& error.getDetails().getErrors() != null
			&& error.getDetails().getErrors().stream().anyMatch(detail -> "deleted".equals(detail.getReason()));
	}

	private boolean matchesDateTime(EventDateTime eventDateTime, LocalDateTime expected) {
		return eventDateTime != null
			&& !Data.isNull(eventDateTime)
			&& eventDateTime.getDate() == null
			&& eventDateTime.getDateTime() != null
			&& !Data.isNull(eventDateTime.getDateTime())
			&& eventDateTime.getDateTime().getValue() == toGoogleDateTime(expected).getValue();
	}

	private boolean isValidGoogleEventId(String eventId) {
		return eventId != null && GOOGLE_EVENT_ID_PATTERN.matcher(eventId).matches();
	}

	private String normalizeText(String value) {
		return value == null ? "" : value;
	}
}
