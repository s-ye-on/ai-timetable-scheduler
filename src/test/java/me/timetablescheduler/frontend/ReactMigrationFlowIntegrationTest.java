package me.timetablescheduler.frontend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.google.api.client.googleapis.auth.oauth2.GoogleTokenResponse;
import me.timetablescheduler.domain.calendar.CalendarService;
import me.timetablescheduler.domain.calendar.external.GoogleCalendarClient;
import me.timetablescheduler.domain.calendar.external.GoogleCalendarClient.EventTiming;
import me.timetablescheduler.domain.recommendation.policy.BusyBlock;
import me.timetablescheduler.domain.calendar.external.GoogleOAuthClient;
import me.timetablescheduler.domain.llm.dto.ParsedTaskResponse;
import me.timetablescheduler.domain.llm.dto.ScheduleIntent;
import me.timetablescheduler.domain.llm.dto.ScheduleIntentResponse;
import me.timetablescheduler.domain.llm.external.OpenAiClient;
import me.timetablescheduler.domain.recommendation.Recommendation;
import me.timetablescheduler.domain.recommendation.RecommendationRepository;
import me.timetablescheduler.domain.task.TaskRepository;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.recommendation.type.PreferredTimeRange;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.domain.task.type.TaskPriority;
import me.timetablescheduler.domain.user.UserRepository;
import me.timetablescheduler.global.exception.CalendarException;
import me.timetablescheduler.global.exception.ExceptionCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 실제 인증·Controller·Service·JPA를 연결하되 외부 API와 실제 DB는 사용하지 않는다. */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:m7-react-flow;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.jpa.hibernate.ddl-auto=create-drop", "spring.sql.init.mode=never"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReactMigrationFlowIntegrationTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 25);
    private static final String SOURCE = "내일 저녁 7시에 알고리즘 공부 1시간";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private UserRepository users;
    @Autowired private RecommendationRepository recommendations;
    @Autowired private TaskRepository tasks;
    @Autowired private CalendarService calendar;
    @MockitoBean private OpenAiClient openAi;
    @MockitoBean private GoogleCalendarClient google;
    @MockitoBean private GoogleOAuthClient oauth;
    @MockitoBean private Clock clock;

    @BeforeEach
    void 고정_시각과_외부_API_응답을_준비한다() {
        when(clock.getZone()).thenReturn(SEOUL);
        when(clock.instant()).thenReturn(TODAY.atTime(10, 0).atZone(SEOUL).toInstant());
        when(openAi.parseScheduleIntent(eq(SOURCE), eq(TODAY), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, new ParsedTaskResponse(
            "알고리즘 공부", TaskCategory.STUDY, 60, TODAY.plusDays(1), null, null,
            PreferredTimeRange.EVENING, null, null, "LLM 요약", false, false, LocalTime.of(19, 0), null)));
        when(oauth.exchangeCode("m7-fixture-code")).thenReturn(new GoogleTokenResponse()
            .setAccessToken("m7-test-only-access").setRefreshToken("m7-test-only-refresh").setExpiresInSeconds(3600L));
        when(google.getBusyBlocks(anyString(), anyString(), any(), any())).thenReturn(List.of());
        when(google.hasMatchingEvent(anyString(), anyString(), anyString(), anyString(), any(), any(), any())).thenReturn(false);
        when(google.createEvent(anyString(), anyString(), anyString(), anyString(), any(), any(), any()))
            .thenAnswer(call -> call.getArgument(2));
    }

    @Test
    void 신규_사용자는_빈_데이터에서_설정하고_미연동_추천_후_명시적으로_연결_등록한다() throws Exception {
        Session session = 회원가입();
        요청(get("/api/auth/me"), session, 200);
        assertThat(요청(get("/timetable-slots"), session, 200).size()).isZero();
        assertThat(요청(get("/tasks"), session, 200).size()).isZero();
        assertThat(요청(get("/preferences"), session, 200).path("customized").asBoolean()).isFalse();
        assertThat(요청(get("/api/calendar/status"), session, 200).path("connected").asBoolean()).isFalse();

        long slotId = 요청(json(post("/timetable-slots"), 수업("MINT")), session, 201).path("id").asLong();
        assertThat(요청(json(put("/timetable-slots/" + slotId), 수업("ROSE")), session, 200).path("color").asText()).isEqualTo("ROSE");
        assertThat(요청(get("/timetable-slots/" + slotId), session, 200).path("color").asText()).isEqualTo("ROSE");
        요청(json(put("/preferences"), Map.of("preferredTimeRange", "EVENING", "scheduleStartTime", "09:00",
            "scheduleEndTime", "22:00", "minimumGapMinutes", 15, "scheduleDensity", "BALANCED", "deadlineTiming", "BALANCED")), session, 200);
        assertThat(요청(get("/preferences"), session, 200).path("minimumGapMinutes").asInt()).isEqualTo(15);

        long taskId = 할_일_저장(session);
        JsonNode generated = 요청(post("/tasks/" + taskId + "/recommendations"), session, 200);
        assertThat(generated.path("recommendations").size()).isBetween(1, 3);
        long candidateId = generated.path("recommendations").get(0).path("id").asLong();
        assertThat(요청(get("/tasks/" + taskId), session, 200).path("status").asText()).isEqualTo("UNSCHEDULED");
        verifyNoInteractions(google);
        assertThat(요청(post("/recommendations/" + candidateId + "/select"), session, 400).path("code").asText())
            .isEqualTo("GOOGLE_CALENDAR_NOT_CONNECTED");
        verify(google, never()).createEvent(anyString(), anyString(), anyString(), anyString(), any(), any(), any());

        Calendar_연결_경계를_Stub으로_완료한다(session);
        assertThat(요청(get("/api/calendar/status"), session, 200).path("connected").asBoolean()).isTrue();
        JsonNode selected = 요청(post("/recommendations/" + candidateId + "/select"), session, 200);
        assertThat(selected.path("status").asText()).isEqualTo("SYNCED");
        assertThat(selected.path("syncRetryable").asBoolean()).isFalse();
        JsonNode restored = 요청(get("/tasks/" + taskId), session, 200);
        assertThat(restored.path("status").asText()).isEqualTo("SCHEDULED");
        assertThat(restored.path("scheduledStartAt").asText()).isEqualTo(selected.path("recommendedStartAt").asText());
        assertThat(restored.path("description").asText()).isEqualTo(SOURCE);
        assertThat(요청(get("/tasks/" + taskId + "/recommendations?includeHistory=true"), session, 200))
            .anySatisfy(item -> assertThat(item.path("status").asText()).isEqualTo("SYNCED"));
        요청(post("/recommendations/" + candidateId + "/select"), session, 200);
        verify(google, times(1)).createEvent(anyString(), anyString(), anyString(), anyString(), any(), any(), any());
        요청(delete("/timetable-slots/" + slotId), session, 204);
        assertThat(요청(get("/timetable-slots"), session, 200).size()).isZero();
    }

    @Test
    void 기존_Task의_실패_동기화를_같은_ID로_복구하고_사용자_격리와_로그아웃을_유지한다() throws Exception {
        Session session = 회원가입();
        Calendar_연결_경계를_Stub으로_완료한다(session);
        long taskId = 할_일_저장(session);
        long candidateId = 요청(post("/tasks/" + taskId + "/recommendations"), session, 200)
            .path("recommendations").get(0).path("id").asLong();
        when(google.createEvent(anyString(), anyString(), anyString(), anyString(), any(), any(), any()))
            .thenThrow(new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_CREATE_FAILED))
            .thenAnswer(call -> call.getArgument(2));
        JsonNode failed = 요청(post("/recommendations/" + candidateId + "/select"), session, 200);
        assertThat(failed.path("status").asText()).isEqualTo("SYNC_FAILED");
        assertThat(failed.path("syncRetryable").asBoolean()).isTrue();
        String eventId = recommendations.findById(candidateId).orElseThrow().getGoogleEventId();
        assertThat(eventId).matches("[0-9a-f]{32}");
        assertThat(요청(get("/tasks/" + taskId), session, 200).path("status").asText()).isEqualTo("SCHEDULED");
        JsonNode history = 요청(get("/tasks/" + taskId + "/recommendations?includeHistory=true"), session, 200);
        assertThat(history).anySatisfy(item -> {
            assertThat(item.path("id").asLong()).isEqualTo(candidateId);
            assertThat(item.path("syncRetryable").asBoolean()).isTrue();
        });

        Session other = 회원가입();
        assertThat(요청(get("/tasks"), other, 200).size()).isZero();
        assertThat(요청(get("/tasks/" + taskId), other, 404).path("code").asText()).isEqualTo("NOT_FOUND_TASK");
        assertThat(요청(get("/tasks/" + taskId + "/recommendations?includeHistory=true"), other, 404)
            .path("code").asText()).isEqualTo("NOT_FOUND_TASK");
        assertThat(요청(post("/recommendations/" + candidateId + "/select"), other, 404).path("code").asText())
            .isEqualTo("NOT_FOUND_RECOMMENDATION");
        assertThat(요청(post("/recommendations/" + candidateId + "/select"), session, 200).path("status").asText()).isEqualTo("SYNCED");
        assertThat(recommendations.findById(candidateId).orElseThrow().getGoogleEventId()).isEqualTo(eventId);
        verify(google, times(2)).createEvent(anyString(), anyString(), eq(eventId), anyString(), any(), any(), any());
        요청(post("/api/auth/logout"), session, 204);
        요청(json(post("/api/auth/refresh"), Map.of("refreshToken", session.refreshToken)), null, 401);
        JsonNode login = 요청(json(post("/api/auth/login"), Map.of("email", session.email, "password", "m7-password123")), null, 200);
        Session loggedIn = new Session(session.email, login.path("accessToken").asText(), login.path("refreshToken").asText());
        assertThat(요청(get("/tasks/" + taskId), loggedIn, 200).path("status").asText()).isEqualTo("SCHEDULED");
    }

    @Test
    void 확정_시작_시각을_30분_늦춰도_소요_시간과_추천_이력이_유지되고_같은_이벤트를_취소한다() throws Exception {
        ScheduledFixture f = 변경할_일정_준비();
        LocalDateTime end = f.target.plusHours(1);
        when(google.changeEventTime(anyString(), eq("fixture-calendar"), eq(f.eventId), eq("\"original\""),
            eq(f.target), eq(end))).thenReturn(new EventTiming(f.target, end, "\"updated\""));

        assertThat(변경_요청(f, null, 200).path("outcome").asText()).isEqualTo("CHANGED");
        JsonNode changed = 요청(get("/tasks/" + f.taskId), f.session, 200);
        assertThat(changed.path("durationMinutes").asInt()).isEqualTo(60);
        assertThat(changed.path("scheduledStartAt").asText()).isEqualTo("2026-10-26T19:30:00");
        assertThat(changed.path("scheduledEndAt").asText()).isEqualTo("2026-10-26T20:30:00");
        assertThat(changed.path("preferredStartTime").asText()).isEqualTo("19:00:00");
        var stored = recommendations.findById(f.candidateId).orElseThrow();
        assertThat(stored.getRecommendedStartAt()).isEqualTo(f.original);
        assertThat(stored.currentStartAt()).isEqualTo(f.target);
        assertThat(stored.getGoogleEventId()).isEqualTo(f.eventId);
        assertThat(변경_요청(f, null, 409).path("code").asText()).isEqualTo("TASK_RESCHEDULE_STALE");

        요청(post("/tasks/" + f.taskId + "/cancel"), f.session, 204);
        verify(google).deleteAppEvent(anyString(), eq("fixture-calendar"), eq(f.eventId));
        verify(google, times(1)).createEvent(anyString(), anyString(), anyString(), anyString(), any(), any(), any());
    }

    @Test
    void 다른_Google_일정이_같은_구간에_있으면_변경을_차단하고_기존_시간을_보존한다() throws Exception {
        ScheduledFixture f = 변경할_일정_준비();
        when(google.getBusyBlocksExceptEvent(anyString(), anyString(), eq(f.eventId), any(), any()))
            .thenReturn(List.of(new BusyBlock(f.original, f.original.plusHours(1))));
        assertThat(변경_요청(f, null, 409).path("code").asText()).isEqualTo("TASK_RESCHEDULE_CONFLICT");
        assertThat(recommendations.findById(f.candidateId).orElseThrow().getPendingRescheduleStartAt()).isNull();
        verify(google, never()).changeEventTime(anyString(), anyString(), anyString(), anyString(), any(), any());
        assertThat(요청(get("/tasks/" + f.taskId), f.session, 200).path("scheduledStartAt").asText())
            .isEqualTo("2026-10-26T19:00:00");
    }

    @Test
    void Google_응답과_조회가_유실돼도_다시_조회해_변경을_확정하며_취소와_다른_확정_경쟁을_막는다() throws Exception {
        ScheduledFixture f = 변경할_일정_준비();
        var target = new EventTiming(f.target, f.target.plusHours(1), "\"updated\"");
        var original = new EventTiming(f.original, f.original.plusHours(1), "\"original\"");
        when(google.readMovableEvent(anyString(), anyString(), eq(f.eventId)))
            .thenReturn(original, original)
            .thenThrow(new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_LOOKUP_FAILED))
            .thenReturn(target);
        when(google.changeEventTime(anyString(), anyString(), eq(f.eventId), anyString(), any(), any()))
            .thenThrow(new CalendarException(ExceptionCode.GOOGLE_CALENDAR_RESCHEDULE_UNCONFIRMED));

        assertThat(변경_요청(f, null, 200).path("outcome").asText()).isEqualTo("PENDING");
        assertThat(요청(get("/tasks/" + f.taskId), f.session, 200).path("scheduledStartAt").asText())
            .isEqualTo("2026-10-26T19:00:00");
        var pending = recommendations.findById(f.candidateId).orElseThrow();
        assertThat(pending.getPendingRescheduleStartAt()).isEqualTo(f.target);
        assertThat(요청(post("/tasks/" + f.taskId + "/cancel"), f.session, 409).path("code").asText())
            .isEqualTo("CONFLICT_USER_OPERATION");
        var competitor = tasks.findById(할_일_저장(f.session)).orElseThrow();
        LocalDateTime overlappingStart = f.target.plusMinutes(50);
        long alternative = recommendations.save(Recommendation.create(competitor.getUser(), competitor,
            overlappingStart, overlappingStart.plusHours(1), 1, 80, "예약 시간과 겹치는 후보")).getId();
        assertThat(요청(post("/recommendations/" + alternative + "/select"), f.session, 409).path("code").asText())
            .isEqualTo("RECOMMENDATION_NO_LONGER_AVAILABLE");

        String check = "/tasks/" + f.taskId + "/reschedule/" + pending.getScheduleRevision() + "/check";
        assertThat(요청(post(check), 회원가입(), 404).path("code").asText()).isEqualTo("NOT_FOUND_TASK");
        assertThat(요청(post(check), f.session, 200).path("outcome").asText()).isEqualTo("CHANGED");
        assertThat(recommendations.findById(f.candidateId).orElseThrow().getPendingRescheduleStartAt()).isNull();
        verify(google, times(1)).changeEventTime(anyString(), anyString(), eq(f.eventId), eq("\"original\""), eq(f.target), eq(f.target.plusHours(1)));
    }

    @Test
    void 기존_시간만_다시_보이면_예약을_유지하고_명시적_동일_재시도만_수행한다() throws Exception {
        ScheduledFixture f = 변경할_일정_준비();
        when(google.changeEventTime(anyString(), anyString(), eq(f.eventId), eq("\"original\""), eq(f.target), eq(f.target.plusHours(1))))
            .thenThrow(new CalendarException(ExceptionCode.GOOGLE_CALENDAR_RESCHEDULE_UNCONFIRMED))
            .thenReturn(new EventTiming(f.target, f.target.plusHours(1), "\"updated\""));
        assertThat(변경_요청(f, null, 200).path("outcome").asText()).isEqualTo("RETRYABLE");
        var pending = recommendations.findById(f.candidateId).orElseThrow();
        String path = "/tasks/" + f.taskId + "/reschedule/" + pending.getScheduleRevision();
        assertThat(요청(post(path + "/check"), f.session, 200).path("outcome").asText()).isEqualTo("RETRYABLE");
        verify(google, times(1)).changeEventTime(anyString(), anyString(), anyString(), anyString(), any(), any());
        assertThat(요청(post(path + "/retry"), f.session, 200).path("outcome").asText()).isEqualTo("CHANGED");
        assertThat(요청(post(path + "/retry"), f.session, 409).path("code").asText()).isEqualTo("TASK_RESCHEDULE_STALE");
        verify(google, times(2)).changeEventTime(anyString(), anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void 변경_예약_뒤_새_충돌이_생기면_기존_시간을_유지한_뒤_취소할_수_있다() throws Exception {
        ScheduledFixture f = 변경할_일정_준비();
        when(google.getBusyBlocksExceptEvent(anyString(), anyString(), eq(f.eventId), any(), any()))
            .thenReturn(List.of(), List.of(new BusyBlock(f.target, f.target.plusHours(1))));
        assertThat(변경_요청(f, null, 409).path("code").asText()).isEqualTo("TASK_RESCHEDULE_CONFLICT");
        var pending = recommendations.findById(f.candidateId).orElseThrow();
        String path = "/tasks/" + f.taskId + "/reschedule/" + pending.getScheduleRevision();
        assertThat(요청(post(path + "/check"), f.session, 200).path("outcome").asText()).isEqualTo("RETRYABLE");
        when(google.keepEventTime(anyString(), eq("fixture-calendar"), eq(f.eventId), eq("\"original\""), eq(pending.getScheduleRevision())))
            .thenReturn(new EventTiming(f.original, f.original.plusHours(1), "fenced"));
        assertThat(요청(post(path + "/keep"), f.session, 200).path("outcome").asText()).isEqualTo("UNCHANGED");
        assertThat(recommendations.findById(f.candidateId).orElseThrow().getPendingRescheduleStartAt()).isNull();
        요청(post("/tasks/" + f.taskId + "/cancel"), f.session, 204);
        verify(google).deleteAppEvent(anyString(), eq("fixture-calendar"), eq(f.eventId));
        verify(google, never()).changeEventTime(anyString(), anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void 외부에서_변경한_제삼의_시간은_덮어쓰지_않는다() throws Exception {
        ScheduledFixture f = 변경할_일정_준비();
        var original = new EventTiming(f.original, f.original.plusHours(1), "original");
        var external = new EventTiming(f.target.plusDays(1), f.target.plusDays(1).plusHours(1), "external");
        when(google.readMovableEvent(anyString(), anyString(), eq(f.eventId))).thenReturn(original, external);
        assertThat(변경_요청(f, null, 200).path("outcome").asText()).isEqualTo("EXTERNAL_CHANGE");
        var pending = recommendations.findById(f.candidateId).orElseThrow();
        assertThat(pending.currentStartAt()).isEqualTo(f.original);
        assertThat(pending.getPendingRescheduleStartAt()).isEqualTo(f.target);
        verify(google, never()).changeEventTime(anyString(), anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void 같은_날_미리보기는_확정과_같은_묶음만_제외하고_Task와_추천_이력을_변경하지_않는다() throws Exception {
        var f = 변경할_일정_준비();
        var task = tasks.findById(f.taskId).orElseThrow();
        var rejected = Recommendation.create(task.getUser(), task, f.original.minusHours(1), f.original,
            2, 80, "같은 묶음에서 선택하지 않은 시간");
        rejected.reject();
        recommendations.save(rejected);
        var older = Recommendation.create(task.getUser(), task, f.target, f.target.plusHours(1),
            1, 80, "이전 묶음의 만료 후보");
        older.expire();
        recommendations.save(older);
        요청(json(put("/preferences"), Map.of("preferredTimeRange", "EVENING", "scheduleStartTime", "18:00",
            "scheduleEndTime", "20:30", "minimumGapMinutes", 0, "scheduleDensity", "BALANCED",
            "deadlineTiming", "BALANCED")), f.session, 200);

        var before = 요청(get("/tasks/" + f.taskId + "/recommendations?includeHistory=true"), f.session, 200);
        var preview = 미리보기(f, "SAME_DAY", 200);
        assertThat(preview.path("scheduleRevision").isNull()).isTrue();
        assertThat(preview.path("candidates").size()).isEqualTo(2);
        assertThat(preview.path("candidates")).extracting(item -> item.path("startAt").asText())
            .containsExactlyInAnyOrder("2026-10-26T18:30:00", "2026-10-26T19:30:00");
        assertThat(preview.path("candidates")).allSatisfy(item ->
            assertThat(item.path("fitScore").asDouble()).isBetween(0.0, 100.0));
        assertThat(요청(get("/tasks/" + f.taskId + "/recommendations?includeHistory=true"), f.session, 200)).isEqualTo(before);
        assertThat(tasks.findById(f.taskId).orElseThrow().getScheduledStartAt()).isEqualTo(f.original);
        assertThat(recommendations.findById(f.candidateId).orElseThrow().getPendingRescheduleStartAt()).isNull();
        assertThat(변경_후보_확정(f, rejected.getRecommendedStartAt(), "SAME_DAY", null, 409).path("code").asText())
            .isEqualTo("TASK_RESCHEDULE_CONDITIONS");
        verify(google, never()).changeEventTime(anyString(), anyString(), anyString(), anyString(), any(), any());
        verify(google, times(1)).createEvent(anyString(), anyString(), anyString(), anyString(), any(), any(), any());
        verify(openAi, times(1)).parseScheduleIntent(eq(SOURCE), eq(TODAY), isNull());
    }

    @Test
    void 다른_날도_가능하면_기간과_마감과_제외일과_필수_시간대를_유지한다() throws Exception {
        Session session = 회원가입();
        Calendar_연결_경계를_Stub으로_완료한다(session);
        var user = users.findByEmail(session.email).orElseThrow();
        var monday = TODAY.plusDays(1);
        var task = tasks.saveAndFlush(Task.create(user, "저녁 공부", TaskCategory.STUDY, 60,
            monday, null, monday, monday.plusWeeks(1), PreferredTimeRange.EVENING, monday.plusDays(4),
            TaskPriority.NORMAL, null, true, true, LocalTime.of(19, 0),
            Set.of(DayOfWeek.THURSDAY), Set.of(monday.plusDays(2))));
        var f = 일정_확정(session, task.getId());
        when(google.getBusyBlocksExceptEvent(anyString(), eq("fixture-calendar"), eq(f.eventId), any(), any()))
            .thenReturn(List.of(new BusyBlock(monday.atTime(18, 0), monday.atTime(22, 0))));

        assertThat(미리보기(f, "SAME_DAY", 200).path("candidates")).isEmpty();
        var candidates = 미리보기(f, "FLEXIBLE_DATE", 200).path("candidates");
        assertThat(candidates.size()).isBetween(2, 3);
        assertThat(candidates).extracting(item -> LocalDateTime.parse(item.path("startAt").asText()).toLocalDate())
            .containsOnly(monday.plusDays(1), monday.plusDays(4));
        assertThat(candidates).allSatisfy(item -> {
            var start = LocalDateTime.parse(item.path("startAt").asText());
            var end = LocalDateTime.parse(item.path("endAt").asText());
            assertThat(start.toLocalTime()).isBetween(LocalTime.of(18, 0), LocalTime.of(21, 0));
            assertThat(end).isEqualTo(start.plusHours(1));
            assertThat(item.path("reason").asText()).doesNotContain("요청한 시작 시각과 일치");
        });
        assertThat(변경_후보_확정(f, monday.plusDays(1).atTime(18, 0), "SAME_DAY", null, 409).path("code").asText())
            .isEqualTo("TASK_RESCHEDULE_CONDITIONS");
        assertThat(변경_후보_확정(f, monday.plusDays(1).atTime(17, 0), "FLEXIBLE_DATE", null, 409).path("code").asText())
            .isEqualTo("TASK_RESCHEDULE_CONDITIONS");
        var target = LocalDateTime.parse(candidates.get(0).path("startAt").asText());
        when(google.changeEventTime(anyString(), eq("fixture-calendar"), eq(f.eventId), anyString(), eq(target), eq(target.plusHours(1))))
            .thenReturn(new EventTiming(target, target.plusHours(1), "updated"));
        assertThat(변경_후보_확정(f, target, "FLEXIBLE_DATE", null, 200).path("outcome").asText()).isEqualTo("CHANGED");
        var moved = tasks.findById(task.getId()).orElseThrow();
        assertThat(moved.getScheduledStartAt()).isEqualTo(target);
        assertThat(moved.getPreferredDate()).isEqualTo(monday);
        assertThat(moved.getPreferredStartTime()).isEqualTo(LocalTime.of(19, 0));
        assertThat(변경_후보_확정(f, target.plusMinutes(30), "FLEXIBLE_DATE", null, 409).path("code").asText())
            .isEqualTo("TASK_RESCHEDULE_STALE");
        verifyNoInteractions(openAi);
    }

    @Test
    void 미리보기_실패는_빈_후보와_구분하고_다른_사용자의_접근과_최종_충돌을_차단한다() throws Exception {
        var f = 변경할_일정_준비();
        요청(get("/tasks/" + f.taskId + "/reschedule/options").param("scope", "SAME_DAY"), 회원가입(), 404);
        var target = 첫_재추천_시각(f);
        when(google.getBusyBlocksExceptEvent(anyString(), anyString(), eq(f.eventId), any(), any()))
            .thenReturn(List.of(new BusyBlock(target, target.plusHours(1))));
        assertThat(변경_후보_확정(f, target, "SAME_DAY", null, 409).path("code").asText())
            .isEqualTo("TASK_RESCHEDULE_CONFLICT");
        when(google.getBusyBlocksExceptEvent(anyString(), anyString(), eq(f.eventId), any(), any()))
            .thenThrow(new CalendarException(ExceptionCode.GOOGLE_CALENDAR_FREE_BUSY_FAILED));
        assertThat(미리보기(f, "SAME_DAY", 502).path("code").asText()).isEqualTo("GOOGLE_CALENDAR_FREE_BUSY_FAILED");
        assertThat(recommendations.findById(f.candidateId).orElseThrow().getPendingRescheduleStartAt()).isNull();
        assertThat(tasks.findById(f.taskId).orElseThrow().getScheduledStartAt()).isEqualTo(f.original);
        verify(google, never()).changeEventTime(anyString(), anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void 재추천_확정_응답이_유실되면_같은_이벤트를_조회해_한번만_변경한다() throws Exception {
        var f = 변경할_일정_준비();
        var target = 첫_재추천_시각(f);
        var original = new EventTiming(f.original, f.original.plusHours(1), "original");
        when(google.readMovableEvent(anyString(), anyString(), eq(f.eventId)))
            .thenReturn(original, original)
            .thenThrow(new CalendarException(ExceptionCode.GOOGLE_CALENDAR_EVENT_LOOKUP_FAILED))
            .thenReturn(new EventTiming(target, target.plusHours(1), "changed"));
        when(google.changeEventTime(anyString(), anyString(), eq(f.eventId), eq("original"), eq(target), eq(target.plusHours(1))))
            .thenThrow(new CalendarException(ExceptionCode.GOOGLE_CALENDAR_RESCHEDULE_UNCONFIRMED));

        assertThat(변경_후보_확정(f, target, "SAME_DAY", null, 200).path("outcome").asText()).isEqualTo("PENDING");
        assertThat(미리보기(f, "SAME_DAY", 409).path("code").asText()).isEqualTo("CONFLICT_USER_OPERATION");
        assertThat(tasks.findById(f.taskId).orElseThrow().getScheduledStartAt()).isEqualTo(f.original);
        String revision = recommendations.findById(f.candidateId).orElseThrow().getScheduleRevision();
        assertThat(요청(post("/tasks/" + f.taskId + "/reschedule/" + revision + "/check"), f.session, 200)
            .path("outcome").asText()).isEqualTo("CHANGED");
        assertThat(tasks.findById(f.taskId).orElseThrow().getScheduledStartAt()).isEqualTo(target);
        assertThat(recommendations.findById(f.candidateId).orElseThrow().getGoogleEventId()).isEqualTo(f.eventId);
        verify(google, times(1)).changeEventTime(anyString(), anyString(), eq(f.eventId), anyString(), any(), any());
        verify(google, times(1)).createEvent(anyString(), anyString(), anyString(), anyString(), any(), any(), any());
    }

    private JsonNode 미리보기(ScheduledFixture f, String scope, int status) throws Exception {
        return 요청(get("/tasks/" + f.taskId + "/reschedule/options").param("scope", scope), f.session, status);
    }

    private LocalDateTime 첫_재추천_시각(ScheduledFixture f) throws Exception {
        return LocalDateTime.parse(미리보기(f, "SAME_DAY", 200).path("candidates").get(0).path("startAt").asText());
    }

    private JsonNode 변경_후보_확정(ScheduledFixture f, LocalDateTime target, String scope, String revision, int status) throws Exception {
        var body = new java.util.HashMap<String, Object>();
        body.put("startAt", target.toString());
        body.put("expectedRevision", revision);
        body.put("scope", scope);
        return 요청(json(post("/tasks/" + f.taskId + "/reschedule"), body), f.session, status);
    }

    private ScheduledFixture 변경할_일정_준비() throws Exception {
        Session session = 회원가입();
        Calendar_연결_경계를_Stub으로_완료한다(session);
        return 일정_확정(session, 할_일_저장(session));
    }

    private ScheduledFixture 일정_확정(Session session, long taskId) throws Exception {
        when(google.resolvePrimaryCalendarId(anyString())).thenReturn("fixture-calendar");
        var generated = 요청(post("/tasks/" + taskId + "/recommendations"), session, 200);
        long candidateId = generated.path("recommendations").get(0).path("id").asLong();
        요청(post("/recommendations/" + candidateId + "/select"), session, 200);
        var selected = recommendations.findById(candidateId).orElseThrow();
        LocalDateTime original = selected.getRecommendedStartAt();
        String eventId = selected.getGoogleEventId();
        when(google.readMovableEvent(anyString(), eq("fixture-calendar"), eq(eventId)))
            .thenReturn(new EventTiming(original, selected.getRecommendedEndAt(), "\"original\""));
        when(google.getBusyBlocksExceptEvent(anyString(), eq("fixture-calendar"), eq(eventId), any(), any()))
            .thenReturn(List.of());
        return new ScheduledFixture(session, taskId, candidateId, eventId, original, original.plusMinutes(30));
    }

    private JsonNode 변경_요청(ScheduledFixture f, String revision, int status) throws Exception {
        var body = new java.util.HashMap<String, Object>();
        body.put("startAt", f.target.toString());
        body.put("expectedRevision", revision);
        return 요청(json(post("/tasks/" + f.taskId + "/reschedule"), body), f.session, status);
    }

    private record ScheduledFixture(Session session, long taskId, long candidateId, String eventId,
                                    LocalDateTime original, LocalDateTime target) {}

    private long 할_일_저장(Session session) throws Exception {
        JsonNode task = 요청(json(post("/tasks/natural-language"), Map.of("message", SOURCE)), session, 201);
        assertThat(task.path("status").asText()).isEqualTo("UNSCHEDULED");
        assertThat(task.path("preferredDate").asText()).isEqualTo("2026-10-26");
        assertThat(task.path("preferredStartTime").asText()).isEqualTo("19:00:00");
        assertThat(task.path("dateRequired").asBoolean()).isFalse();
        assertThat(task.path("timeRequired").asBoolean()).isFalse();
        return task.path("id").asLong();
    }

    private void Calendar_연결_경계를_Stub으로_완료한다(Session session) {
        // Google 동의/HTTP callback의 E2E가 아닌, 토큰 교환 외부 경계를 Stub한 실제 연결 Service다.
        calendar.connect("m7-fixture-code", users.findByEmail(session.email).orElseThrow().getId());
    }

    private Session 회원가입() throws Exception {
        String email = "m7-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        JsonNode token = 요청(json(post("/api/auth/register"), Map.of("name", "통합 학생", "email", email,
            "password", "m7-password123")), null, 201);
        assertThat(token.path("accessToken").asText()).isNotBlank();
        assertThat(token.path("refreshToken").asText()).isNotBlank();
        return new Session(email, token.path("accessToken").asText(), token.path("refreshToken").asText());
    }

    private Map<String, String> 수업(String color) {
        return Map.of("subjectName", "알고리즘", "dayOfWeek", "MONDAY", "location", "공학관",
            "startTime", "10:00", "endTime", "11:00", "color", color);
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, Object body) throws Exception {
        return request.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body));
    }

    private JsonNode 요청(MockHttpServletRequestBuilder request, Session session, int statusCode) throws Exception {
        if (session != null) request.header("Authorization", "Bearer " + session.accessToken);
        String body = mvc.perform(request).andExpect(status().is(statusCode)).andReturn().getResponse().getContentAsString();
        return body.isBlank() ? mapper.nullNode() : mapper.readTree(body);
    }

    private record Session(String email, String accessToken, String refreshToken) {}
}
