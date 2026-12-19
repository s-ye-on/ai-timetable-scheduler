package me.timetablescheduler.domain.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.google.api.client.auth.oauth2.TokenResponse;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import me.timetablescheduler.auth.jwt.JwtTokenService;
import me.timetablescheduler.domain.calendar.external.GoogleCalendarClient;
import me.timetablescheduler.domain.calendar.external.GoogleCalendarWeek;
import me.timetablescheduler.domain.calendar.external.GoogleOAuthClient;
import me.timetablescheduler.domain.recommendation.Recommendation;
import me.timetablescheduler.domain.recommendation.RecommendationRepository;
import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.TaskRepository;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.domain.task.type.TaskPriority;
import me.timetablescheduler.domain.user.User;
import me.timetablescheduler.domain.user.UserRepository;
import me.timetablescheduler.global.exception.CalendarException;
import me.timetablescheduler.global.exception.ExceptionCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CalendarWeekIntegrationTest {
	private static final String PATH = "/api/calendar/events";
	private static final LocalDate MONDAY = LocalDate.of(2026, 12, 14);
	private static final LocalDateTime START = MONDAY.atTime(12, 0);
	private static final String PRIMARY = "primary-fixture";
	@Autowired MockMvc mvc;
	@Autowired JwtTokenService jwt;
	@Autowired UserRepository users;
	@Autowired CalendarTokenRepository tokens;
	@Autowired TaskRepository tasks;
	@Autowired RecommendationRepository recommendations;
	@MockitoBean GoogleCalendarClient calendar;
	@MockitoBean GoogleOAuthClient oauth;

	@Test
	void 본인_기본_캘린더의_현행_이벤트만_연결하고_인증정보와_외부_ID를_숨긴다() throws Exception {
		User owner = user("owner");
		connect(owner, LocalDateTime.now().plusDays(1));
		Recommendation synced = schedule(owner, PRIMARY, "event01");
		synced.sync("event01");
		schedule(user("other"), PRIMARY, "event02");
		schedule(owner, "previous-account", "event03");
		Recommendation canceled = schedule(owner, PRIMARY, "event04");
		canceled.sync("event04");
		canceled.beginCancellation(PRIMARY);
		canceled.finishCancellation();
		Recommendation failed = schedule(owner, PRIMARY, "event05");
		failed.failSync();
		schedule(owner, null, "event06");
		long taskCount = tasks.count();
		when(calendar.readPrimaryWeek("fixture-access", MONDAY))
			.thenReturn(week("event01", "event02", "event03", "event04", "event05", "event06"));
		var response = mvc.perform(request(owner).param("weekStart", MONDAY.toString()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.weekStart").value("2026-12-14"))
			.andExpect(jsonPath("$.items.length()").value(6))
			.andExpect(jsonPath("$.items[0].linkedTaskId").value(synced.getTask().getId()))
			.andExpect(jsonPath("$.items[0].startAt").value("2026-12-14T12:00:00+09:00"))
			.andExpect(jsonPath("$.items[1].linkedTaskId").doesNotExist())
			.andExpect(jsonPath("$.items[2].linkedTaskId").doesNotExist())
			.andExpect(jsonPath("$.items[3].linkedTaskId").doesNotExist())
			.andExpect(jsonPath("$.items[4].linkedTaskId").value(failed.getTask().getId()))
			.andExpect(jsonPath("$.items[5].linkedTaskId").doesNotExist())
			.andReturn().getResponse();
		assertThat(response.getHeader("Cache-Control")).contains("no-store", "private");
		assertThat(response.getContentAsString()).doesNotContain(PRIMARY, "event0", "fixture-access", "fixture-refresh");
		assertThat(failed.getStatus()).isEqualTo(RecommendationStatus.SYNC_FAILED);
		assertThat(tasks.count()).isEqualTo(taskCount);
		verify(calendar).readPrimaryWeek("fixture-access", MONDAY);
		verifyNoMoreInteractions(calendar);
	}

	@Test
	void 비로그인과_잘못된_주와_미연동은_Google에_요청하지_않는다() throws Exception {
		User owner = user("unlinked");
		mvc.perform(get(PATH).param("weekStart", MONDAY.toString())).andExpect(status().isUnauthorized());
		mvc.perform(request(owner)).andExpect(status().isBadRequest());
		mvc.perform(request(owner).param("weekStart", "2026-02-31")).andExpect(status().isBadRequest());
		mvc.perform(request(owner).param("weekStart", "2026-12-15")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_CALENDAR_WEEK"));
		mvc.perform(request(owner).param("weekStart", MONDAY.toString())).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("GOOGLE_CALENDAR_NOT_CONNECTED"));
		verifyNoInteractions(calendar, oauth);
	}

	@Test
	void 만료된_토큰을_갱신하고_빈_주와_일시_장애와_권한_거절을_구분한다() throws Exception {
		User owner = user("expired");
		connect(owner, LocalDateTime.now().minusDays(1));
		when(oauth.refreshAccessToken("fixture-refresh")).thenReturn(
			new TokenResponse().setAccessToken("new-access").setExpiresInSeconds(3600L));
		when(calendar.readPrimaryWeek("new-access", MONDAY)).thenReturn(new GoogleCalendarWeek(PRIMARY, List.of()))
			.thenThrow(new CalendarException(ExceptionCode.GOOGLE_CALENDAR_LIST_FAILED))
			.thenThrow(new CalendarException(ExceptionCode.GOOGLE_CALENDAR_REAUTH_REQUIRED));
		mvc.perform(request(owner).param("weekStart", MONDAY.toString())).andExpect(status().isOk())
			.andExpect(jsonPath("$.items").isEmpty());
		mvc.perform(request(owner).param("weekStart", MONDAY.toString())).andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("GOOGLE_CALENDAR_LIST_FAILED"));
		mvc.perform(request(owner).param("weekStart", MONDAY.toString())).andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("GOOGLE_CALENDAR_REAUTH_REQUIRED"));
		verify(oauth).refreshAccessToken("fixture-refresh");
	}

	@Test
	void 철회된_갱신_권한은_목록_요청_없이_재연결을_안내한다() throws Exception {
		User owner = user("revoked");
		connect(owner, LocalDateTime.now().minusDays(1));
		when(oauth.refreshAccessToken("fixture-refresh")).thenThrow(new GoogleOAuthClient.InvalidGrantException());
		mvc.perform(request(owner).param("weekStart", MONDAY.toString())).andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("GOOGLE_CALENDAR_REAUTH_REQUIRED"));
		verifyNoInteractions(calendar);
	}

	private MockHttpServletRequestBuilder request(User user) {
		return get(PATH).header("Authorization", "Bearer " + jwt.generateAccessToken(user.getEmail()));
	}

	private User user(String name) {
		return users.saveAndFlush(new User(name, name + "@example.com", "encoded"));
	}

	private void connect(User user, LocalDateTime expiry) {
		tokens.saveAndFlush(CalendarToken.create(user, "fixture-access", "fixture-refresh", expiry));
	}

	private Recommendation schedule(User user, String calendarId, String eventId) {
		Task task = tasks.save(Task.create(user, "모임", TaskCategory.PERSONAL, 60, null, null,
			null, null, null, null, TaskPriority.NORMAL, null));
		var recommendation = Recommendation.create(user, task, START, START.plusHours(1), 1, 70, "test");
		recommendation.reserveCalendarSync(eventId, calendarId);
		task.schedule(START, START.plusHours(1));
		return recommendations.saveAndFlush(recommendation);
	}

	private GoogleCalendarWeek week(String... ids) {
		var start = START.atOffset(ZoneOffset.ofHours(9));
		return new GoogleCalendarWeek(PRIMARY, Arrays.stream(ids).map(id -> new GoogleCalendarWeek.Occurrence(
			id, "모임", true, start, start.plusHours(1), null, null)).toList());
	}
}
