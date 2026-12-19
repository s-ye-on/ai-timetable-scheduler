package me.timetablescheduler.domain.calendar.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.api.client.http.HttpTransport;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import me.timetablescheduler.global.exception.CalendarException;
import me.timetablescheduler.global.exception.ExceptionCode;
import org.junit.jupiter.api.Test;

class GoogleCalendarWeekTest {
	private static final LocalDate MONDAY = LocalDate.of(2026, 12, 14);
	private final ArrayDeque<MockLowLevelHttpResponse> responses = new ArrayDeque<>();
	private final List<String> urls = new ArrayList<>();
	private final GoogleCalendarClient client = new GoogleCalendarClient(
		new GoogleCalendarProperties("test", "test", "http://localhost", "test", "test", "Asia/Seoul"),
		new HttpTransport() {
			@Override
			protected LowLevelHttpRequest buildRequest(String method, String url) throws IOException {
				assertThat(method).isEqualTo("GET");
				urls.add(URLDecoder.decode(url, StandardCharsets.UTF_8));
				return new MockLowLevelHttpRequest(url).setResponse(responses.removeFirst());
			}
		});

	@Test
	void 빈_페이지도_넘기고_변경된_회차와_비점유_일정을_남기며_취소와_중복은_뺀다() {
		primary();
		respond(200, """
			{"nextPageToken":"p2","items":[]}
			""");
		respond(200, """
			{"nextPageToken":"p3","items":[
			 {"id":"series_1","status":"cancelled"},
			 {"id":"series_2","recurringEventId":"series","summary":"옮긴 모임",
			  "originalStartTime":{"dateTime":"2026-12-15T10:00:00+09:00"},
			  "start":{"dateTime":"2026-12-15T16:30:00Z"},"end":{"dateTime":"2026-12-15T17:30:00Z"}},
			 {"id":"series_3","recurringEventId":"series","transparency":"transparent",
			  "start":{"dateTime":"2026-12-17T10:00:00+09:00"},"end":{"dateTime":"2026-12-17T11:00:00+09:00"}}]}
			""");
		respond(200, """
			{"items":[{"id":"series_3","transparency":"transparent",
			  "start":{"dateTime":"2026-12-17T10:00:00+09:00"},"end":{"dateTime":"2026-12-17T11:00:00+09:00"}}]}
			""");
		var events = client.readPrimaryWeek("test", MONDAY).events();
		assertThat(events).extracting(GoogleCalendarWeek.Occurrence::id).containsExactly("series_2", "series_3");
		assertThat(events.getFirst().startAt()).isEqualTo("2026-12-16T01:30:00+09:00");
		assertThat(events.getLast().busy()).isFalse();
		assertThat(events.getLast().title()).isEqualTo("Google 일정");
		assertThat(urls.get(1)).contains("/calendars/primary-id/events", "singleEvents=true", "showDeleted=false",
			"summary", "nextPageToken").doesNotContain("attendees", "description", "location");
		assertThat(urls.getLast()).contains("pageToken=p3");
	}

	@Test
	void 해외_종일은_날짜를_유지하고_시간_일정은_서울_주간과_겹치는_구간만_선택한다() {
		respond(200, "{\"id\":\"us\",\"timeZone\":\"America/Los_Angeles\"}");
		respond(200, """
			{"items":[
			 {"id":"before","start":{"date":"2026-12-12"},"end":{"date":"2026-12-14"}},
			 {"id":"multiday","start":{"date":"2026-12-13"},"end":{"date":"2026-12-16"}},
			 {"id":"sunday","start":{"date":"2026-12-20"},"end":{"date":"2026-12-21"}},
			 {"id":"next","start":{"date":"2026-12-21"},"end":{"date":"2026-12-22"}},
			 {"id":"old","start":{"dateTime":"2026-12-13T14:00:00Z"},"end":{"dateTime":"2026-12-13T15:00:00Z"}},
			 {"id":"across","start":{"dateTime":"2026-12-13T14:00:00Z"},"end":{"dateTime":"2026-12-13T16:00:00Z"}},
			 {"id":"late","start":{"dateTime":"2026-12-20T15:00:00Z"},"end":{"dateTime":"2026-12-20T16:00:00Z"}}]}
			""");
		var week = client.readPrimaryWeek("test", MONDAY);
		assertThat(week.calendarId()).isEqualTo("us");
		assertThat(week.events()).extracting(GoogleCalendarWeek.Occurrence::id)
			.containsExactly("multiday", "sunday", "across");
		assertThat(week.events().getFirst().endDateExclusive()).isEqualTo(MONDAY.plusDays(2));
		assertThat(week.events().get(1).startDate()).isEqualTo(MONDAY.plusDays(6));
		assertThat(urls.getLast()).contains("timeMin=2026-12-13T15:00:00", "timeMax=2026-12-21T08:00:00");
	}

	@Test
	void 중간_페이지_장애나_반복_토큰은_부분_목록으로_응답하지_않는다() {
		primary();
		respond(200, "{\"items\":[{\"id\":\"x\",\"start\":{\"date\":\"2026-12-14\"},\"end\":{\"date\":\"2026-12-15\"}}],\"nextPageToken\":\"x\"}");
		respond(503, "{\"error\":{\"message\":\"unavailable\"}}");
		expectFailure(ExceptionCode.GOOGLE_CALENDAR_LIST_FAILED);
		primary();
		respond(200, "{\"nextPageToken\":\"loop\"}");
		respond(200, "{\"nextPageToken\":\"loop\"}");
		expectFailure(ExceptionCode.GOOGLE_CALENDAR_LIST_FAILED);
	}

	@Test
	void 잘못된_이벤트를_빈_일정으로_해석하지_않는다() {
		primary();
		respond(200, "{\"items\":[{\"id\":\"broken\",\"start\":{\"date\":\"2026-12-14\"}}]}");
		expectFailure(ExceptionCode.GOOGLE_CALENDAR_LIST_FAILED);
	}

	@Test
	void 인증_거절과_일시적인_요청_제한을_구별한다() {
		respond(401, "{\"error\":{\"message\":\"invalid\"}}");
		expectFailure(ExceptionCode.GOOGLE_CALENDAR_REAUTH_REQUIRED);
		primary();
		respond(403, "{\"error\":{\"errors\":[{\"reason\":\"rateLimitExceeded\"}]}}");
		expectFailure(ExceptionCode.GOOGLE_CALENDAR_LIST_FAILED);
		primary();
		respond(403, "{\"error\":{\"errors\":[{\"reason\":\"insufficientPermissions\"}]}}");
		expectFailure(ExceptionCode.GOOGLE_CALENDAR_REAUTH_REQUIRED);
	}

	@Test
	void 갱신_권한_철회와_일시_실패를_구분하되_기존_토큰_오류_코드를_유지한다() {
		var transport = new com.google.api.client.testing.http.MockHttpTransport.Builder()
			.setLowLevelHttpResponse(new MockLowLevelHttpResponse().setStatusCode(400)
				.setContentType("application/json").setContent("{\"error\":\"invalid_grant\"}")).build();
		var properties = new GoogleCalendarProperties("test", "test", "http://localhost", "test", "test", "Asia/Seoul");
		assertThatThrownBy(() -> new GoogleOAuthClient(properties, transport).refreshAccessToken("test"))
			.isInstanceOfSatisfying(GoogleOAuthClient.InvalidGrantException.class,
				error -> assertThat(error.getExceptionCode()).isEqualTo(ExceptionCode.GOOGLE_OAUTH_TOKEN_REFRESH_FAILED));
		var offline = new com.google.api.client.testing.http.MockHttpTransport.Builder()
			.setLowLevelHttpResponse(new MockLowLevelHttpResponse().setStatusCode(503)
				.setContentType("application/json").setContent("{\"error\":\"temporarily_unavailable\"}")).build();
		assertThatThrownBy(() -> new GoogleOAuthClient(properties, offline).refreshAccessToken("test"))
			.isExactlyInstanceOf(CalendarException.class)
			.isInstanceOfSatisfying(CalendarException.class,
				error -> assertThat(error.getExceptionCode()).isEqualTo(ExceptionCode.GOOGLE_OAUTH_TOKEN_REFRESH_FAILED));
	}

	private void expectFailure(ExceptionCode code) {
		assertThatThrownBy(() -> client.readPrimaryWeek("test", MONDAY)).isInstanceOfSatisfying(
			CalendarException.class, e -> assertThat(e.getExceptionCode()).isEqualTo(code));
	}

	private void primary() {
		respond(200, "{\"id\":\"primary-id\",\"timeZone\":\"Asia/Seoul\"}");
	}

	private void respond(int status, String body) {
		responses.add(new MockLowLevelHttpResponse().setStatusCode(status).setContentType("application/json").setContent(body));
	}
}
