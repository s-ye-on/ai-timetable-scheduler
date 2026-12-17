package me.timetablescheduler.domain.llm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.*;
import java.util.Map;
import java.util.UUID;
import me.timetablescheduler.auth.jwt.JwtTokenService;
import me.timetablescheduler.domain.calendar.CalendarService;
import me.timetablescheduler.domain.llm.dto.*;
import me.timetablescheduler.domain.llm.external.OpenAiClient;
import me.timetablescheduler.domain.recommendation.Recommendation;
import me.timetablescheduler.domain.recommendation.RecommendationRepository;
import me.timetablescheduler.domain.recommendation.type.PreferredTimeRange;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.TaskRepository;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.domain.task.type.TaskPriority;
import me.timetablescheduler.domain.user.User;
import me.timetablescheduler.domain.user.UserRepository;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.LlmException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:schedule-intent;MODE=MySQL;DB_CLOSE_DELAY=-1")
class ScheduleIntentIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService jwt;
    @Autowired UserRepository users;
    @Autowired TaskRepository tasks;
    @Autowired RecommendationRepository recommendations;
    @MockitoBean OpenAiClient client;
    @MockitoBean CalendarService calendar;
    @MockitoBean Clock clock;
    User user;
    long recommendationCount;

    @BeforeEach
    void 격리된_사용자와_기준일을_준비한다() {
        when(clock.instant()).thenReturn(Instant.parse("2026-10-19T01:00:00Z"));
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        user = users.save(new User("테스트", "intent-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com", "test-only-hash"));
        recommendationCount = recommendations.count();
    }

    @Test
    void 신규_요청은_한번_분석하고_원문과_선택한_소요시간을_한번_저장한다() throws Exception {
        String source = "공부 2시간";
        when(client.parseScheduleIntent(eq(source), any(), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, 초안(source)));
        요청(Map.of("message", source, "durationOverrideMinutes", 90))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.kind").value("CREATED"))
            .andExpect(jsonPath("$.task.durationMinutes").value(90))
            .andExpect(jsonPath("$.task.description").value(source));
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).hasSize(1);
        verify(client, only()).parseScheduleIntent(source, LocalDate.of(2026, 10, 19), null);
        assertThat(recommendations.count()).isEqualTo(recommendationCount);
        verifyNoInteractions(calendar);
    }

    @ParameterizedTest
    @EnumSource(value = ScheduleIntent.class, names = {"RESCHEDULE", "CLARIFY", "UNSUPPORTED"})
    void 생성_외_의도는_한번_분석하고_할일과_추천과_캘린더를_변경하지_않는다(ScheduleIntent intent) throws Exception {
        String source = "내일 독서 모임 저녁 8시로 바꿔줘";
        when(client.parseScheduleIntent(eq(source), any(), isNull())).thenReturn(생성외_분석(intent));
        요청(Map.of("message", source, "durationOverrideMinutes", 180))
            .andExpect(status().isOk()).andExpect(jsonPath("$.kind").value(intent.name()))
            .andExpect(jsonPath("$.task").doesNotExist());
        저장_없음();
        verify(client, only()).parseScheduleIntent(source, LocalDate.of(2026, 10, 19), null);
    }

    @Test
    void 날짜_역할을_선택해_재검색해도_같은_이름의_일정을_다시_분석하거나_변경하지_않는다() throws Exception {
        String source = "내일 독서 모임 저녁 8시로 바꿔줘";
        LocalDateTime first = LocalDateTime.of(2026, 10, 20, 17, 0);
        LocalDateTime second = first.plusDays(3);
        Task firstTask = 확정_일정(first);
        Task secondTask = 확정_일정(second);
        User other = users.save(new User("다른 사용자", "peer-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com", "test-only-hash"));
        Task otherTask = 확정_일정(other, first);
        when(client.parseScheduleIntent(eq(source), any(), isNull()))
            .thenReturn(생성외_분석(ScheduleIntent.RESCHEDULE));

        요청(Map.of("message", source, "durationOverrideMinutes", 60))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.kind").value("RESCHEDULE"))
            .andExpect(jsonPath("$.reschedule.ambiguousDate").value("2026-10-20"))
            .andExpect(jsonPath("$.reschedule.target.date").isEmpty())
            .andExpect(jsonPath("$.reschedule.change.date").isEmpty());

        대상_검색(Map.of("title", "독서 모임", "date", "2026-10-20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.candidates[0].taskId").value(firstTask.getId()))
            .andExpect(jsonPath("$.candidates[0].durationMinutes").value(120));

        대상_검색(Map.of("title", "독서 모임"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(2))
            .andExpect(jsonPath("$.candidates[0].taskId").value(firstTask.getId()))
            .andExpect(jsonPath("$.candidates[1].taskId").value(secondTask.getId()));

        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId()))
            .extracting(Task::getScheduledStartAt)
            .containsExactlyInAnyOrder(first, second);
        assertThat(tasks.findById(otherTask.getId())).get().extracting(Task::getScheduledStartAt).isEqualTo(first);
        assertThat(recommendations.count()).isEqualTo(recommendationCount + 3);
        verify(client, only()).parseScheduleIntent(source, LocalDate.of(2026, 10, 19), null);
        verifyNoInteractions(calendar);
    }

    @Test
    void 변경_대상_검색은_인증과_제목_또는_날짜가_필요하다() throws Exception {
        mvc.perform(post("/tasks/reschedule/targets").contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"독서 모임\"}"))
            .andExpect(status().isUnauthorized());
        대상_검색(Map.of("title", " ", "startTime", "17:00"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(client);
        저장_없음();
    }

    @Test
    void 사용자가_신규_의도를_선택한_재제출은_별도_한번의_분석을_수행한다() throws Exception {
        String source = "독서 모임 저녁 8시로 해줘";
        when(client.parseScheduleIntent(eq(source), any(), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CLARIFY, null));
        var parsed = new ParsedTaskResponse("독서 모임", TaskCategory.APPOINTMENT, null, null, null, null,
            PreferredTimeRange.EVENING, null, null, source, false, false, LocalTime.of(20, 0), null);
        when(client.parseScheduleIntent(eq(source), any(), eq(ScheduleIntent.CREATE)))
            .thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, parsed));
        요청(Map.of("message", source)).andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("CLARIFY"));
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).isEmpty();
        요청(Map.of("message", source, "requestedOperation", "CREATE")).andExpect(status().isCreated());
        verify(client, times(1)).parseScheduleIntent(source, LocalDate.of(2026, 10, 19), null);
        verify(client, times(1)).parseScheduleIntent(source, LocalDate.of(2026, 10, 19), ScheduleIntent.CREATE);
        verifyNoMoreInteractions(client);
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).singleElement().satisfies(task -> {
            assertThat(task.getTitle()).isEqualTo("독서 모임");
            assertThat(task.getPreferredStartTime()).isEqualTo(LocalTime.of(20, 0));
        });
        verifyNoInteractions(calendar);
    }

    @ParameterizedTest
    @EnumSource(value = ScheduleIntent.class, names = {"RESCHEDULE", "UNSUPPORTED", "CLARIFY"})
    void 신규_선택이_변경과_미지원과_확인필요_응답을_강제_생성으로_바꾸지_않는다(ScheduleIntent intent) throws Exception {
        when(client.parseScheduleIntent(any(), any(), eq(ScheduleIntent.CREATE))).thenReturn(생성외_분석(intent));
        요청(Map.of("message", "회의를 옮겨줘", "requestedOperation", "CREATE"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.kind").value(intent.name()));
        저장_없음();
    }

    @Test
    void 신규_선택을_해도_필수_날짜가_없으면_저장하지_않는다() throws Exception {
        var invalid = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, null, null, null, null, null, null, null, true, false, null, null);
        when(client.parseScheduleIntent(any(), any(), eq(ScheduleIntent.CREATE))).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, invalid));
        요청(Map.of("message", "공부", "requestedOperation", "CREATE")).andExpect(status().isBadRequest());
        저장_없음();
    }

    @Test
    void 분석_통신_실패는_추가호출이나_저장으로_우회하지_않는다() throws Exception {
        when(client.parseScheduleIntent(any(), any(), isNull())).thenThrow(new LlmException(ExceptionCode.OPENAI_API_FAILED));
        요청(Map.of("message", "공부")).andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("OPENAI_API_FAILED"));
        verify(client, times(1)).parseScheduleIntent(any(), any(), isNull());
        verifyNoMoreInteractions(client);
        저장_없음();
    }

    @Test
    void 인증되지_않은_요청은_분석_전에_차단한다() throws Exception {
        mvc.perform(post("/tasks/natural-language/submit").contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"공부\"}"))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(client);
        저장_없음();
    }

    @ParameterizedTest
    @EnumSource(value = ScheduleIntent.class, names = {"RESCHEDULE", "CLARIFY", "UNSUPPORTED"})
    void 기존_생성_API로_접근해도_변경이나_미지원_요청은_저장하지_않는다(ScheduleIntent intent) throws Exception {
        when(client.parseScheduleIntent(any(), any(), isNull())).thenReturn(생성외_분석(intent));
        mvc.perform(post("/tasks/natural-language").header("Authorization", "Bearer " + jwt.generateAccessToken(user.getEmail()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"독서 모임을 옮겨줘\"}"))
            .andExpect(status().isBadRequest());
        저장_없음();
        verify(client, only()).parseScheduleIntent("독서 모임을 옮겨줘", LocalDate.of(2026, 10, 19), null);
    }

    @Test
    void 신규_선택후에도_필수_날짜와_제외요일의_모순은_차단한다() throws Exception {
        String source = "10월 24일에만 공부하고 주말은 빼줘";
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, 120, LocalDate.of(2026, 10, 24), null,
            null, null, null, null, source, true, false, null, null, null, null,
            java.util.Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY));
        when(client.parseScheduleIntent(any(), any(), eq(ScheduleIntent.CREATE))).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));
        요청(Map.of("message", source, "requestedOperation", "CREATE"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.reasonCode").value("REQUIRED_DATE_EXCLUDED"));
        저장_없음();
    }

    @ParameterizedTest
    @ValueSource(strings = {"RESCHEDULE", "UNSUPPORTED", "0", ""})
    void 신규_선택이_아닌_힌트는_분석과_저장_전에_차단한다(String operation) throws Exception {
        요청(Map.of("message", "독서 모임 저녁 8시로 해줘", "requestedOperation", operation))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(client);
        저장_없음();
    }

    private ScheduleIntentResponse 생성외_분석(ScheduleIntent intent) {
        if (intent == ScheduleIntent.RESCHEDULE) {
            return new ScheduleIntentResponse(intent, null, new RescheduleAnalysis(
                new RescheduleAnalysis.Target("독서 모임", null, null),
                new RescheduleAnalysis.Change(null, LocalTime.of(20, 0), null),
                LocalDate.of(2026, 10, 20)
            ));
        }
        return new ScheduleIntentResponse(intent, null);
    }

    private Task 확정_일정(LocalDateTime start) {
        return 확정_일정(user, start);
    }

    private Task 확정_일정(User owner, LocalDateTime start) {
        LocalDateTime end = start.plusHours(2);
        var task = tasks.save(Task.create(owner, "독서 모임", TaskCategory.APPOINTMENT, 120,
            null, null, null, null, null, null, TaskPriority.NORMAL, null));
        var recommendation = Recommendation.create(owner, task, start, end, 1, 80, "검증용");
        recommendation.select();
        recommendation.sync("test-event-" + task.getId());
        task.schedule(start, end);
        recommendations.save(recommendation);
        return tasks.save(task);
    }

    private ResultActions 대상_검색(Map<String, ?> body) throws Exception {
        return mvc.perform(post("/tasks/reschedule/targets")
            .header("Authorization", "Bearer " + jwt.generateAccessToken(user.getEmail()))
            .contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(body)));
    }

    private ParsedTaskResponse 초안(String source) {
        return new ParsedTaskResponse("공부", TaskCategory.STUDY, 120, null, null, null, null, null, null, source);
    }
    private ResultActions 요청(Map<String, ?> body) throws Exception {
        return mvc.perform(post("/tasks/natural-language/submit").header("Authorization", "Bearer " + jwt.generateAccessToken(user.getEmail()))
            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)));
    }
    private void 저장_없음() {
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).isEmpty();
        assertThat(recommendations.count()).isEqualTo(recommendationCount);
        verifyNoInteractions(calendar);
    }
}
