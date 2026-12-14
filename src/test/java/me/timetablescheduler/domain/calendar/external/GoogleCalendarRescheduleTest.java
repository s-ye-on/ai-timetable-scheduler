package me.timetablescheduler.domain.calendar.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.api.client.http.HttpTransport;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import me.timetablescheduler.global.exception.CalendarException;
import me.timetablescheduler.global.exception.ExceptionCode;
import org.junit.jupiter.api.Test;

class GoogleCalendarRescheduleTest {
	private static final String CALENDAR = "calendar-1";
	private static final String EVENT = "12345678";
	private static final String TOKEN = "test-only-token";
	private static final LocalDateTime START = LocalDateTime.parse("2026-10-26T19:30");
	private static final LocalDateTime END = START.plusHours(1);
	private static final GoogleCalendarProperties PROPERTIES =
		new GoogleCalendarProperties("fixture", "fixture", "http://localhost", "fixture", "fixture", "Asia/Seoul");

	@Test
	void 같은_이벤트에_이전_ETag를_붙이고_시작과_종료만_수정한다() throws Exception {
		var transport = new FixtureTransport(response(200, """
			{"id":"12345678","status":"confirmed","etag":"updated",
			 "extendedProperties":{"private":{"timetableSchedulerSyncId":"12345678"}},
			 "start":{"dateTime":"2026-10-26T19:30:00+09:00"},"end":{"dateTime":"2026-10-26T20:30:00+09:00"}}
			"""));
		var timing = new GoogleCalendarClient(PROPERTIES, transport).changeEventTime(TOKEN, CALENDAR, EVENT, "original", START, END);
		assertThat(timing.matches(START, END)).isTrue();
		var request = transport.requests.getFirst();
		assertThat(request.getUrl()).contains("/calendars/calendar-1/events/12345678");
		assertThat(request.getFirstHeaderValue("If-Match")).isEqualTo("original");
		// The default HTTP transport uses the SDK's method override when native PATCH is unavailable.
		assertThat(request.getFirstHeaderValue("X-HTTP-Method-Override")).isEqualTo("PATCH");
		assertThat(request.getContentAsString()).contains("start", "end", "19:30", "20:30")
			.doesNotContain("summary", "description", "attendees", "extendedProperties");
	}

	@Test
	void 기존_시간을_유지할_때_시간은_보내지_않고_이전_ETag로_다른_변경을_차단한다() throws Exception {
		String event = """
			{"id":"12345678","status":"confirmed","etag":"original",
			 "extendedProperties":{"private":{"timetableSchedulerSyncId":"12345678","other":"keep"}},
			 "start":{"dateTime":"2026-10-26T19:30:00+09:00"},"end":{"dateTime":"2026-10-26T20:30:00+09:00"}}
			""";
		var transport = new FixtureTransport(response(200, event), response(200, event.replace("original", "fenced")));
		var result = new GoogleCalendarClient(PROPERTIES, transport).keepEventTime(TOKEN, CALENDAR, EVENT, "original", "operation");
		assertThat(result.matches(START, END)).isTrue();
		assertThat(result.etag()).isEqualTo("fenced");
		var request = transport.requests.getLast();
		assertThat(request.getFirstHeaderValue("If-Match")).isEqualTo("original");
		assertThat(request.getContentAsString()).contains("timetableSchedulerSyncId", "other", "timetableSchedulerRescheduleFence")
			.doesNotContain("\"dateTime\"", "\"start\"", "\"end\"");
	}

	@Test
	void 본인_이벤트만_빼고_다른_이벤트와_종일_반복_인스턴스를_다음_페이지까지_확인한다() {
		var transport = new FixtureTransport(
			response(200, """
				{"timeZone":"Asia/Seoul","nextPageToken":"more","items":[
				  {"id":"12345678","status":"confirmed","start":{"dateTime":"2026-10-26T19:00:00+09:00"},"end":{"dateTime":"2026-10-26T20:00:00+09:00"}},
				  {"id":"parallel","status":"confirmed","start":{"dateTime":"2026-10-26T19:00:00+09:00"},"end":{"dateTime":"2026-10-26T20:00:00+09:00"}},
				  {"id":"free","transparency":"transparent"},
				  {"id":"canceled","status":"cancelled"}]}
				"""),
			response(200, """
				{"timeZone":"Asia/Seoul","items":[
				  {"id":"repeating_20261026","status":"confirmed","start":{"date":"2026-10-26"},"end":{"date":"2026-10-27"}}]}
				"""));
		var busy = new GoogleCalendarClient(PROPERTIES, transport).getBusyBlocksExceptEvent(TOKEN, CALENDAR, EVENT, START, END);
		assertThat(busy).hasSize(2);
		assertThat(busy.getFirst().startAt()).isEqualTo(START.minusMinutes(30));
		assertThat(busy.getLast().startAt()).isEqualTo(START.toLocalDate().atStartOfDay());
		assertThat(busy.getLast().endAt()).isEqualTo(START.toLocalDate().plusDays(1).atStartOfDay());
		assertThat(transport.requests.getFirst().getUrl()).contains("singleEvents=true").doesNotContain("summary");
		assertThat(transport.requests.getLast().getUrl()).contains("pageToken=more");
	}

	@Test
	void 다른_Google_계정이면_이벤트를_읽거나_수정하지_않는다() {
		var transport = new FixtureTransport(response(200, "{\"id\":\"different-calendar\"}"));
		var client = new GoogleCalendarClient(PROPERTIES, transport);
		assertThatThrownBy(() -> client.readMovableEvent(TOKEN, CALENDAR, EVENT))
			.isInstanceOfSatisfying(CalendarException.class,
				error -> assertThat(error.getExceptionCode()).isEqualTo(ExceptionCode.TASK_RESCHEDULE_ACCOUNT_MISMATCH));
		assertThat(transport.requests).hasSize(1);
	}

	@Test
	void 다음_페이지_오류를_빈_시간으로_처리하지_않는다() {
		var transport = new FixtureTransport(response(200, "{\"nextPageToken\":\"more\"}"),
			response(503, "{\"error\":{\"message\":\"offline fixture\"}}"));
		var client = new GoogleCalendarClient(PROPERTIES, transport);
		assertThatThrownBy(() -> client.getBusyBlocksExceptEvent(TOKEN, CALENDAR, EVENT, START, END))
			.isInstanceOfSatisfying(CalendarException.class,
				error -> assertThat(error.getExceptionCode()).isEqualTo(ExceptionCode.GOOGLE_CALENDAR_FREE_BUSY_FAILED));
	}

	private static MockLowLevelHttpResponse response(int status, String body) {
		return new MockLowLevelHttpResponse().setStatusCode(status).setContentType("application/json").setContent(body);
	}

	/** HttpTransport의 기본 메서드 지원 범위를 사용해 JDK와 같은 PATCH 우회 경로를 검증한다. */
	private static class FixtureTransport extends HttpTransport {
		private final ArrayDeque<MockLowLevelHttpResponse> responses;
		private final List<MockLowLevelHttpRequest> requests = new ArrayList<>();

		private FixtureTransport(MockLowLevelHttpResponse... responses) {
			this.responses = new ArrayDeque<>(Arrays.asList(responses));
		}

		@Override
		protected LowLevelHttpRequest buildRequest(String method, String url) throws IOException {
			var request = new MockLowLevelHttpRequest(url).setResponse(responses.removeFirst());
			requests.add(request);
			return request;
		}
	}
}
