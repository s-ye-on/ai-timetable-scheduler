package me.timetablescheduler.domain.llm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.*;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import me.timetablescheduler.auth.jwt.JwtTokenService;
import me.timetablescheduler.domain.calendar.CalendarService;
import me.timetablescheduler.domain.llm.dto.DateRange;
import me.timetablescheduler.domain.llm.dto.ParsedTaskResponse;
import me.timetablescheduler.domain.llm.dto.ScheduleIntent;
import me.timetablescheduler.domain.llm.dto.ScheduleIntentResponse;
import me.timetablescheduler.domain.llm.dto.ScopedExclusion;
import me.timetablescheduler.domain.llm.external.OpenAiClient;
import me.timetablescheduler.domain.preference.Preference;
import me.timetablescheduler.domain.preference.PreferenceRepository;
import me.timetablescheduler.domain.preference.type.DeadlineTiming;
import me.timetablescheduler.domain.preference.type.ScheduleDensity;
import me.timetablescheduler.domain.recommendation.policy.BusyBlock;
import me.timetablescheduler.domain.recommendation.service.RecommendationService;
import me.timetablescheduler.domain.recommendation.type.PreferredTimeRange;
import me.timetablescheduler.domain.recommendation.type.RecommendationMatchType;
import me.timetablescheduler.domain.task.TaskRepository;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.domain.task.type.TaskStatus;
import me.timetablescheduler.domain.user.User;
import me.timetablescheduler.domain.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:llm-policy;MODE=MySQL;DB_CLOSE_DELAY=-1")
class LlmNaturalLanguageIntegrationTest {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JwtTokenService jwt;
    @Autowired private UserRepository users;
    @Autowired private TaskRepository tasks;
    @Autowired private PreferenceRepository preferences;
    @Autowired private RecommendationService recommendations;
    @Autowired private me.timetablescheduler.domain.recommendation.RecommendationRepository recommendationRepository;
    @MockitoBean private OpenAiClient client;
    @MockitoBean private CalendarService calendar;
    @MockitoBean private Clock clock;
    private User user;

    @BeforeEach
    void 격리된_사용자와_기준_시각을_준비한다() {
        when(clock.instant()).thenReturn(Instant.parse("2026-10-19T01:00:00Z"));
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        user = users.save(new User("정책", "policy-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com", "test-only-hash"));
        preferences.save(Preference.create(user, PreferredTimeRange.ANYTIME, LocalTime.of(9, 0), LocalTime.of(22, 0),
            0, ScheduleDensity.BALANCED, DeadlineTiming.BALANCED));
        when(calendar.getCalendarBusyBlocksOrEmpty(any(), any(), any())).thenReturn(List.of());
    }

    @Test
    void 이번_주말만_제외한_날짜는_HTTP_응답과_주가_바뀐_뒤_재추천에도_유지된다() throws Exception {
        String source = "이번 주말만 빼고 공부 1시간";
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, null, null, null,
            null, null, null, source, false, false, null, null, null, null, Set.of(),
            List.of(new ScopedExclusion(
                ScopedExclusion.Scope.THIS_WEEK,
                List.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), null)), Set.of());
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));

        String body = mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.excludedDaysOfWeek").isEmpty())
            .andExpect(jsonPath("$.excludedDates", org.hamcrest.Matchers.containsInAnyOrder("2026-10-24", "2026-10-25")))
            .andReturn().getResponse().getContentAsString();
        long taskId = mapper.readTree(body).path("id").longValue();
        var initial = recommendations.recommend(user.getId(), taskId);
        assertThat(initial.recommendations()).isNotEmpty().allSatisfy(candidate ->
            assertThat(candidate.recommendedStartAt().toLocalDate())
                .isNotIn(LocalDate.of(2026, 10, 24), LocalDate.of(2026, 10, 25)));
        when(clock.instant()).thenReturn(Instant.parse("2026-10-26T01:00:00Z"));

        mvc.perform(get("/tasks/{id}", taskId).header("Authorization", 토큰()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.excludedDates", org.hamcrest.Matchers.containsInAnyOrder("2026-10-24", "2026-10-25")));
        assertThat(recommendations.recommend(user.getId(), taskId).recommendations()).isNotEmpty();
        verify(client, times(1)).parseScheduleIntent(source, LocalDate.of(2026, 10, 19), null);
    }

    @Test
    void 다다음_주말_이틀만_저장하고_나중에_같은_과제를_재추천해도_그_날짜만_빠진다() throws Exception {
        String source = "다다음 주말은 피해서 과제 2시간 잡아줘";
        LocalDate saturday = LocalDate.of(2026, 11, 7);
        LocalDate sunday = saturday.plusDays(1);
        var raw = new ParsedTaskResponse("과제", TaskCategory.ASSIGNMENT, 120, null, null, null,
            null, null, null, source, false, false, null, null, null, null, Set.of(), List.of(
                new ScopedExclusion(ScopedExclusion.Scope.DATE, List.of(), saturday),
                new ScopedExclusion(ScopedExclusion.Scope.DATE, List.of(), sunday)), Set.of());
        when(client.parseScheduleIntent(source, LocalDate.of(2026, 10, 19), null)).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));
        String body = mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.durationMinutes").value(120))
            .andExpect(jsonPath("$.excludedDaysOfWeek").isEmpty())
            .andExpect(jsonPath("$.preferredStartDate").isEmpty())
            .andExpect(jsonPath("$.preferredEndDate").isEmpty())
            .andExpect(jsonPath("$.deadline").isEmpty())
            .andReturn().getResponse().getContentAsString();
        long taskId = mapper.readTree(body).path("id").longValue();
        var first = recommendations.recommend(user.getId(), taskId);
        assertThat(first.recommendations()).isNotEmpty();
        verify(calendar).getCalendarBusyBlocksOrEmpty(user.getId(), LocalDate.of(2026, 10, 19).atStartOfDay(),
            LocalDate.of(2026, 11, 2).atStartOfDay());

        when(clock.instant()).thenReturn(Instant.parse("2026-11-02T01:00:00Z"));
        mvc.perform(get("/tasks/{id}", taskId).header("Authorization", 토큰()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.excludedDates", org.hamcrest.Matchers.containsInAnyOrder("2026-11-07", "2026-11-08")));
        // 11/2~15 중 제외한 주말에만 자리가 있으면 추천할 수 없다.
        var beforeWeekend = new BusyBlock(LocalDate.of(2026, 11, 2).atStartOfDay(), saturday.atStartOfDay());
        var afterWeekend = new BusyBlock(sunday.plusDays(1).atStartOfDay(), LocalDate.of(2026, 11, 16).atStartOfDay());
        when(calendar.getCalendarBusyBlocksOrEmpty(any(), any(), any())).thenReturn(List.of(beforeWeekend, afterWeekend));
        assertThat(recommendations.recommend(user.getId(), taskId).recommendations()).isEmpty();

        // 다음 토·일도 비워 두면 그 주말은 실제 후보로 복원된다.
        when(calendar.getCalendarBusyBlocksOrEmpty(any(), any(), any())).thenReturn(List.of(beforeWeekend,
            new BusyBlock(sunday.plusDays(1).atStartOfDay(), saturday.plusWeeks(1).atStartOfDay())));
        assertThat(recommendations.recommend(user.getId(), taskId).recommendations()).isNotEmpty().allSatisfy(candidate ->
            assertThat(candidate.recommendedStartAt().toLocalDate()).isIn(saturday.plusWeeks(1), sunday.plusWeeks(1)));
        verify(client, only()).parseScheduleIntent(source, LocalDate.of(2026, 10, 19), null);
    }

    @Test
    void 이전에_거절된_실측_요청_아홉_건의_제외_날짜를_한_번의_분석으로_저장한다() throws Exception {
        try (var input = getClass().getResourceAsStream("/llm/date-exclusion-replay.json")) {
            var cases = mapper.readTree(input);
            assertThat(cases.size()).isEqualTo(9);
            for (var row : cases) {
                String source = row.get("text").asString();
                var at = OffsetDateTime.parse(row.get("requestedAt").asString());
                var raw = mapper.treeToValue(row.get("raw"), ParsedTaskResponse.class);
                when(clock.instant()).thenReturn(at.toInstant());
                String token = 토큰();
                when(client.parseScheduleIntent(source, at.toLocalDate(), null)).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));

                var response = mvc.perform(post("/tasks/natural-language").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
                    .andExpect(status().isCreated()).andReturn().getResponse();
                long id = mapper.readTree(response.getContentAsString()).get("id").longValue();
                var saved = mvc.perform(get("/tasks/{id}", id).header("Authorization", token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.excludedDaysOfWeek").isEmpty())
                    .andExpect(jsonPath("$.durationMinutes").value(120)).andReturn().getResponse();
                var dates = mapper.readTree(saved.getContentAsString()).get("excludedDates");
                assertThat(dates.values()).as(row.get("id").asString())
                    .containsExactlyInAnyOrderElementsOf(row.get("expectedDates").values());
                verify(client).parseScheduleIntent(source, at.toLocalDate(), null);
            }
        }
        verifyNoMoreInteractions(client);
        verifyNoInteractions(calendar);
        assertThat(recommendationRepository.findAll()).noneMatch(c -> c.getUser().getId().equals(user.getId()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "목요일 저녁 7시에 알고리즘 공부 2시간|THURSDAY|19:00|120|2026-10-22|EVENING",
        "목요일 19시 10분에 공부하고 싶어|THURSDAY|19:10|60|2026-10-22|EVENING",
        "오늘 밤 한 시에 공부 1시간|NULL|01:00|60|2026-10-20|NULL",
        "다음 주 월요일 점심에 공부 1시간|MONDAY|NULL|60|2026-10-26|LUNCH"
    }, nullValues = "NULL")
    void G01_G04_G37_G39_실제_파서부터_저장과_추천까지_연결한다(String source, DayOfWeek day,
        LocalTime time, int duration, LocalDate expectedDate, PreferredTimeRange band) throws Exception {
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, duration, null, day, null,
            time == null ? band : null, null, null, null, false, false, time, null);
        when(client.parseScheduleIntent(eq(source), eq(LocalDate.of(2026, 10, 19)), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));
        var response = mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.preferredDate").value(expectedDate.toString()))
            .andExpect(jsonPath("$.dateRequired").value(false)).andExpect(jsonPath("$.timeRequired").value(false))
            .andExpect(jsonPath("$.status").value("UNSCHEDULED")).andReturn();
        long id = mapper.readTree(response.getResponse().getContentAsString()).get("id").asLong();
        var saved = tasks.findById(id).orElseThrow();
        assertThat(saved.getPreferredDate()).isEqualTo(expectedDate);
        assertThat(saved.getPreferredDayOfWeek()).isNull();
        assertThat(saved.getPreferredStartTime()).isEqualTo(time);
        assertThat(saved.getPreferredTimeRange()).isEqualTo(band);
        assertThat(saved.getPreferredStartDate()).isNull();
        assertThat(saved.getPreferredEndDate()).isNull();
        assertThat(saved.getDescription()).isEqualTo(source);
        var generated = recommendations.recommend(user.getId(), id);
        assertThat(generated.recommendations()).isNotEmpty();
        if (time != null && time.getHour() >= 9) {
            assertThat(generated.recommendations()).anySatisfy(candidate -> {
                assertThat(candidate.recommendedStartAt()).isEqualTo(expectedDate.atTime(time));
                assertThat(candidate.matchType()).isEqualTo(RecommendationMatchType.EXACT);
                assertThat(candidate.score()).isEqualTo(89);
            });
        }
        assertThat(tasks.findById(id).orElseThrow().getStatus()).isEqualTo(TaskStatus.UNSCHEDULED);
        assertThat(raw.preferredDate()).isNull();
        verify(calendar, never()).createEvent(any(), any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"반드시 목요일 저녁 7시에만 가능해", "이번 주 안에 화요일 점심이면 좋겠어"})
    void G02_G05_활동명_누락은_정확한_400_응답이며_Task와_추천을_생성하지_않는다(String source) throws Exception {
        when(client.parseScheduleIntent(anyString(), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, new ParsedTaskResponse(
            null, null, null, null, DayOfWeek.THURSDAY, null, null, null, null, null,
            true, true, LocalTime.of(19, 0), "활동명 확인 필요")));
        mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_LLM_TITLE"))
            .andExpect(jsonPath("$.message").value("어떤 일정을 계획하고 계신가요? 일정 이름을 포함하여 알려주세요."));
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).isEmpty();
        verify(calendar, never()).createEvent(any(), any(), any(), any(), any(), any());
        verifyNoInteractions(calendar);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "NULL", value = {
        "2026년 10월 22일 저녁 7시 10분 30초에 공부 1시간|19:10",
        "목요일 19:10:30에 공부 1시간|19:10",
        "목요일 19시 10분 0초에 공부 1시간|19:10",
        "목요일 저녁 7시 30초에 공부 1시간|19:00",
        "목요일 저녁7시 10분 30초에 공부 1시간|19:10",
        "목요일 오후7시10분30초에 공부 1시간|19:10",
        "목요일19시10분30초에 공부 1시간|19:10",
        "월/화 중 하루에 공부 1시간|NULL",
        "월요일 / 화요일 중 하루에 공부 1시간|NULL",
        "월/화/수 중 하루에 공부 1시간|NULL",
        "한 시간 뒤에 공부 1시간 잡아줘|NULL",
        "1시간 후에 공부 1시간 잡아줘|NULL",
        "30분 뒤에 공부 1시간 잡아줘|NULL",
        "한 시간 반 후에 공부 1시간 잡아줘|NULL"
    })
    void 미지원_조건이_LLM_응답에서_유실되어도_400으로_거절하고_데이터를_생성하지_않는다(
        String source, LocalTime truncatedTime) throws Exception {
        // 잘못된 LLM 응답의 description을 신뢰하지 않고 실제 요청 원문을 검사해야 한다.
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60,
            truncatedTime == null ? null : LocalDate.of(2026, 10, 22), null,
            source.contains("/") ? new me.timetablescheduler.domain.llm.dto.DateRange(
                LocalDate.of(2026, 10, 17), LocalDate.of(2026, 10, 20)) : null,
            null, null, null, "공부 1시간", false, false, truncatedTime, null);
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));

        mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(truncatedTime != null ? "UNSUPPORTED_LLM_START_SECONDS" : "LLM_CLARIFICATION_REQUIRED"))
            .andExpect(jsonPath("$.message").value(truncatedTime != null
                ? "초 단위 시작 시간은 지원하지 않아요. 분 단위로 입력해 주세요."
                : me.timetablescheduler.global.exception.ExceptionCode.LLM_CLARIFICATION_REQUIRED.getMessage()));
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).isEmpty();
        assertThat(recommendationRepository.findAll()).noneMatch(candidate -> candidate.getUser().getId().equals(user.getId()));
        verifyNoInteractions(calendar);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
        "true,NULL,201,OK", "false,NULL,400,LLM_CLARIFICATION_REQUIRED",
        "true,19:00,400,INVALID_LLM_PARSE_RESULT"
    })
    void 정상_필수시간대는_저장하고_필수누락과_시간대모순은_저장하지_않는다(
        boolean timeRequired, LocalTime time, int status, String errorCode) throws Exception {
        String source = "오후에만 공부 1시간";
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, null, null, null,
            PreferredTimeRange.AFTERNOON, null, null, source, false, timeRequired, time, null);
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));
        var result = mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))));
        result.andExpect(status().is(status));
        var saved = tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId());
        if (status == 201) {
            result.andExpect(jsonPath("$.timeRequired").value(true))
                .andExpect(jsonPath("$.dateRequired").value(false));
            assertThat(saved).hasSize(1);
            assertThat(saved.getFirst().getPreferredTimeRange()).isEqualTo(PreferredTimeRange.AFTERNOON);
        } else {
            result.andExpect(jsonPath("$.code").value(errorCode));
            assertThat(saved).isEmpty();
        }
        assertThat(recommendationRepository.findAll()).noneMatch(candidate -> candidate.getUser().getId().equals(user.getId()));
        verifyNoInteractions(calendar);
    }

    @Test
    void 주말_제외는_할_일을_저장하고_다시_조회해도_보존한다() throws Exception {
        String source = "주말을 제외하고 영어공부 4시간";
        var raw = new ParsedTaskResponse("영어공부", TaskCategory.STUDY, 240, null, null, null,
            null, null, null, source, false, false, null, null, null, null,
            Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY));
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));

        var created = mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.excludedDaysOfWeek", org.hamcrest.Matchers.containsInAnyOrder("SATURDAY", "SUNDAY")))
            .andExpect(jsonPath("$.dateRequired").value(false))
            .andReturn();
        long id = mapper.readTree(created.getResponse().getContentAsString()).path("id").asLong();
        mvc.perform(get("/tasks/{taskId}", id).header("Authorization", 토큰()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.excludedDaysOfWeek", org.hamcrest.Matchers.containsInAnyOrder("SATURDAY", "SUNDAY")))
            .andExpect(jsonPath("$.description").value(source));

        verify(client, times(1)).parseScheduleIntent(eq(source), any(LocalDate.class), isNull());
        verifyNoInteractions(calendar);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @ValueSource(strings = "10월 24일은 토요일이라 주말 제외 조건과 충돌해요.")
    void 필수_날짜가_제외_요일이면_모델_문구와_무관하게_같은_사유로_차단한다(String clarification)
        throws Exception {
        String source = "10월 24일에만 공부 1시간, 주말 빼고";
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, LocalDate.of(2026, 10, 24),
            null, null, null, null, null, source, true, false, null, clarification, null, null,
            Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY));
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));

        mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("LLM_CLARIFICATION_REQUIRED"))
            .andExpect(jsonPath("$.reasonCode").value("REQUIRED_DATE_EXCLUDED"))
            .andExpect(content().string(org.hamcrest.Matchers.not(
                org.hamcrest.Matchers.containsString("10월 24일은 토요일이라 주말 제외 조건과 충돌해요."))));
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).isEmpty();
        verify(client, times(1)).parseScheduleIntent(eq(source), any(LocalDate.class), isNull());
        verifyNoInteractions(calendar);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "7시에만 과제할 수 있어|AM_PM_REQUIRED",
        "시험 기간 주말만 빼고 과제 1시간|SCOPED_WEEKDAY_EXCLUSION_UNSUPPORTED"
    })
    void 현재_검사로_확인한_오전_오후_누락과_특정_기간_제외를_구분한다(String source, String reasonCode)
        throws Exception {
        var raw = new ParsedTaskResponse("과제", TaskCategory.ASSIGNMENT, 60, null, null, null,
            null, null, null, source, false, true, LocalTime.of(19, 0), null);
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));

        mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("LLM_CLARIFICATION_REQUIRED"))
            .andExpect(jsonPath("$.reasonCode").value(reasonCode));
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "금요일에만 과제 1시간, 주말 빼고|false",
        "10월 24일에만 과제 1시간, 주말 빼고|true"
    })
    void 모델의_날짜나_허용_기간을_검증할_수_없으면_충돌을_단정하지_않는다(String source, boolean invalidRange)
        throws Exception {
        DateRange range = invalidRange ? new DateRange(null, LocalDate.of(2026, 10, 25)) : null;
        var raw = new ParsedTaskResponse("과제", TaskCategory.ASSIGNMENT, 60, LocalDate.of(2026, 10, 24),
            null, range, null, null, null, source, true, false, null, "주말 조건과 충돌합니다.", null, null,
            Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY));
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));

        mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("LLM_CLARIFICATION_REQUIRED"))
            .andExpect(jsonPath("$.reasonCode").doesNotHaveJsonPath());
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).isEmpty();
    }

    @Test
    void 선호_날짜의_요일이_제외되어도_필수_날짜_충돌로_차단하지_않는다() throws Exception {
        String source = "가능하면 10월 24일에 공부 1시간, 주말 빼고";
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, LocalDate.of(2026, 10, 24),
            null, null, null, null, null, source, false, false, null, null, null, null,
            Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY));
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));

        mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.dateRequired").value(false))
            .andExpect(jsonPath("$.excludedDaysOfWeek", org.hamcrest.Matchers.containsInAnyOrder("SATURDAY", "SUNDAY")));
    }

    @Test
    void 모델이_명시한_제외를_놓치면_저장된_빈_목록에서도_그_한계가_드러난다() throws Exception {
        String source = "주말 빼고 영어공부 4시간";
        var raw = new ParsedTaskResponse("영어공부", TaskCategory.STUDY, 240, null, null, null,
            null, null, null, source, false, false, null, null);
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));
        mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.excludedDaysOfWeek").isEmpty())
            .andExpect(jsonPath("$.excludedDates").isEmpty());
        verify(client, only()).parseScheduleIntent(eq(source), any(LocalDate.class), isNull());
        verifyNoInteractions(calendar);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "NULL", value = {
        "“주말 빼고 떠나는 여행” 독서 1시간|NULL",
        "‘평일 제외하고 떠나는 여행’ 책 읽기 1시간|NULL",
        "주말여행 사진 정리 1시간|NULL",
        "평일 일기 정리 1시간|NULL",
        "주말 계획표에서 사진을 빼고 보고서 작성 1시간|NULL",
        "초등 수학 공부 1시간|NULL",
        "30초 영상 편집 1시간|NULL",
        "월/화 수업자료 복습 1시간|NULL",
        "UI/UX 과제 1시간|NULL",
        "뒤풀이 준비 1시간|NULL",
        "한 시간 뒤풀이 자료 정리|NULL",
        "한 시간 강의 복습|NULL",
        "보고서 뒷부분 뒤에 결론 추가 1시간|NULL",
        "목요일 19시 10분에 30초 영상 편집 1시간|19:10",
        "목요일 저녁7시10분에 30초 영상 편집 1시간|19:10",
        "목요일19시10분에 공부 1시간|19:10",
        "목요일 19:10에 공부 1시간|19:10"
    })
    void 초_슬래시_뒤가_활동명에_있어도_정상_요청은_실제_Task로_저장한다(
        String source, LocalTime time) throws Exception {
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, null,
            source.startsWith("목요일") ? DayOfWeek.THURSDAY : null, null,
            null, null, null, source, false, false, time, null);
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));
        var response = mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("UNSCHEDULED"))
            .andReturn();
        long id = mapper.readTree(response.getResponse().getContentAsString()).path("id").asLong();
        var saved = tasks.findById(id).orElseThrow();
        assertThat(saved.getDescription()).isEqualTo(source);
        assertThat(saved.getPreferredStartTime()).isEqualTo(time);
        assertThat(saved.getDateRequired()).isFalse();
        assertThat(saved.getTimeRequired()).isFalse();
        assertThat(saved.getDurationMinutes()).isEqualTo(60);
        verifyNoInteractions(calendar);
    }

    @ParameterizedTest
    @ValueSource(strings = {"한 시간 뒤에 공부할래", "한 시간 뒤부터 공부할래"})
    void 상대_시각은_저장_재조회_재추천에서_이동하지_않고_지난_후에는_추천하지_않는다(String source) throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-10-19T01:00:45Z"));
        var task = 상대_Task_생성(source);
        var target = LocalDate.of(2026, 10, 19).atTime(11, 1);
        assertThat(task.getPreferredDate()).isEqualTo(target.toLocalDate());
        assertThat(task.getPreferredStartTime()).isEqualTo(target.toLocalTime());
        assertThat(task.getDateRequired()).isTrue();
        assertThat(task.getTimeRequired()).isTrue();
        when(clock.instant()).thenReturn(Instant.parse("2026-10-19T01:20:00Z"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/tasks/" + task.getId())
                .header("Authorization", 토큰()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.preferredDate").value("2026-10-19"))
            .andExpect(jsonPath("$.preferredStartTime").value("11:01:00"))
            .andExpect(jsonPath("$.dateRequired").value(true)).andExpect(jsonPath("$.timeRequired").value(true))
            .andExpect(jsonPath("$.relativeStartMode").doesNotExist());
        for (int repeat = 0; repeat < 2; repeat++) {
            var generated = recommendations.recommend(user.getId(), task.getId()).recommendations();
            assertThat(generated).hasSize(1);
            assertThat(generated.getFirst().recommendedStartAt()).isEqualTo(target);
            assertThat(generated.getFirst().recommendedEndAt()).isEqualTo(target.plusHours(1));
        }
        when(clock.instant()).thenReturn(target.atZone(ZoneId.of("Asia/Seoul")).toInstant());
        assertThat(recommendations.recommend(user.getId(), task.getId()).recommendations()).isEmpty();
        assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.UNSCHEDULED);
        verify(calendar, never()).createEvent(any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    void 상대_시각이_가용_시간_밖이면_낮_시간_대안으로_완화하지_않는다() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-10-19T14:30:00Z"));
        var task = 상대_Task_생성("한 시간 뒤부터 공부할래");
        assertThat(task.getPreferredDate()).isEqualTo(LocalDate.of(2026, 10, 20));
        assertThat(task.getPreferredStartTime()).isEqualTo(LocalTime.of(0, 30));
        assertThat(recommendations.recommend(user.getId(), task.getId()).recommendations()).isEmpty();
        verify(calendar, never()).createEvent(any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    void 고정된_상대_시각이_충돌하면_다른_시각의_대안을_만들지_않는다() throws Exception {
        var task = 상대_Task_생성("한 시간 뒤에 공부할래");
        var target = LocalDate.of(2026, 10, 19).atTime(11, 0);
        when(calendar.getCalendarBusyBlocksOrEmpty(any(), any(), any())).thenReturn(List.of(
            new me.timetablescheduler.domain.recommendation.policy.BusyBlock(target, target.plusHours(1))));
        assertThat(recommendations.recommend(user.getId(), task.getId()).recommendations()).isEmpty();
        verify(calendar, never()).createEvent(any(), any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void 상대_후보_생성_후_새_충돌이나_시각_경과가_생기면_T07이_등록을_차단한다(boolean past) throws Exception {
        var task = 상대_Task_생성("한 시간 뒤에 공부할래");
        var candidate = recommendations.recommend(user.getId(), task.getId()).recommendations().getFirst();
        when(calendar.isConnected(user.getId())).thenReturn(true);
        var target = candidate.recommendedStartAt();
        when(calendar.getCalendarBusyBlocks(any(), any(), any())).thenReturn(past ? List.of() : List.of(
            new me.timetablescheduler.domain.recommendation.policy.BusyBlock(target, target.plusHours(1))));
        if (past) when(clock.instant()).thenReturn(target.atZone(ZoneId.of("Asia/Seoul")).toInstant());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> recommendations.select(user.getId(), candidate.id()))
            .isInstanceOfSatisfying(me.timetablescheduler.global.exception.RecommendationException.class,
                error -> assertThat(error.getExceptionCode().name()).isEqualTo("RECOMMENDATION_NO_LONGER_AVAILABLE"));
        assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.UNSCHEDULED);
        verify(calendar, never()).createEvent(any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    void 상대_일정의_T08_복구는_지난_목표시각과_이벤트_ID를_바꾸거나_중복_생성하지_않는다() throws Exception {
        var task = 상대_Task_생성("한 시간 뒤에 공부할래");
        var candidate = recommendations.recommend(user.getId(), task.getId()).recommendations().getFirst();
        when(calendar.isConnected(user.getId())).thenReturn(true);
        when(calendar.getCalendarBusyBlocks(any(), any(), any())).thenReturn(List.of());
        when(calendar.hasMatchingEvent(any(), any(), any(), any(), any(), any())).thenReturn(false, false, true);
        when(calendar.createEvent(any(), any(), any(), any(), any(), any())).thenThrow(
            new me.timetablescheduler.global.exception.CalendarException(
                me.timetablescheduler.global.exception.ExceptionCode.GOOGLE_CALENDAR_EVENT_CREATE_FAILED));
        var failed = recommendations.select(user.getId(), candidate.id());
        assertThat(failed.status().name()).isEqualTo("SYNC_FAILED");
        String eventId = recommendationRepository.findById(candidate.id()).orElseThrow().getGoogleEventId();
        when(clock.instant()).thenReturn(candidate.recommendedEndAt().plusHours(1).atZone(ZoneId.of("Asia/Seoul")).toInstant());
        var recovered = recommendations.select(user.getId(), candidate.id());
        assertThat(recovered.status().name()).isEqualTo("SYNCED");
        var saved = recommendationRepository.findById(candidate.id()).orElseThrow();
        assertThat(saved.getGoogleEventId()).isEqualTo(eventId);
        assertThat(saved.getRecommendedStartAt()).isEqualTo(candidate.recommendedStartAt());
        assertThat(tasks.findById(task.getId()).orElseThrow().getScheduledStartAt()).isEqualTo(candidate.recommendedStartAt());
        verify(calendar, org.mockito.Mockito.times(1)).createEvent(any(), any(), any(), any(), any(), any());
    }

    private me.timetablescheduler.domain.task.Task 상대_Task_생성(String source) throws Exception {
        when(client.parseScheduleIntent(eq(source), any(LocalDate.class), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, new ParsedTaskResponse(
            "공부", TaskCategory.STUDY, null, null, null, null, null, null, null, source,
            true, true, null, null, me.timetablescheduler.domain.llm.dto.RelativeStartMode.EXACT, 60)));
        var response = mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(java.util.Map.of("message", source))))
            .andExpect(status().isCreated()).andReturn();
        return tasks.findById(mapper.readTree(response.getResponse().getContentAsString()).path("id").asLong()).orElseThrow();
    }

    @ParameterizedTest
    @CsvSource({"공부하고 싶어,,,60", "공부 2시간,120,,120", "공부 2시간,120,60,60", "공부하고 싶어,,120,120", "공부 1시간,60,180,180"})
    void 소요_시간은_직접_선택한_값과_문장과_기본값_순으로_저장하고_다시_불러온다(
        String message, Integer parsed, Integer selected, int expected) throws Exception {
        when(client.parseScheduleIntent(eq(message), any(), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, new ParsedTaskResponse(
            "공부", TaskCategory.STUDY, parsed, null, null, null, null, null, null, message)));
        var request = mapper.createObjectNode().put("message", message);
        if (selected != null) request.put("durationOverrideMinutes", selected.intValue());
        var result = mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.durationMinutes").value(expected))
            .andExpect(jsonPath("$.description").value(message)).andReturn();
        long id = mapper.readTree(result.getResponse().getContentAsString()).path("id").longValue();
        mvc.perform(get("/tasks/{id}", id).header("Authorization", 토큰()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.durationMinutes").value(expected));
        verify(client, only()).parseScheduleIntent(message, LocalDate.of(2026, 10, 19), null);
        verifyNoInteractions(calendar);
    }

    @Test
    void 직접_입력한_구십_분은_추천_길이에만_적용하고_한_시간_뒤_시작_조건을_보존한다() throws Exception {
        String message = "한 시간 뒤에 공부할래";
        when(client.parseScheduleIntent(eq(message), any(), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, new ParsedTaskResponse(
            "공부", TaskCategory.STUDY, null, null, null, null, null, null, null, message,
            true, true, null, null, me.timetablescheduler.domain.llm.dto.RelativeStartMode.EXACT, 60)));
        var result = mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(
                    java.util.Map.of("message", message, "durationOverrideMinutes", 90))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.durationMinutes").value(90)).andReturn();
        long id = mapper.readTree(result.getResponse().getContentAsString()).path("id").longValue();
        verifyNoInteractions(calendar);
        var start = LocalDate.of(2026, 10, 19).atTime(11, 0);
        assertThat(recommendations.recommend(user.getId(), id).recommendations()).singleElement().satisfies(candidate -> {
            assertThat(candidate.recommendedStartAt()).isEqualTo(start);
            assertThat(candidate.recommendedEndAt()).isEqualTo(start.plusMinutes(90));
        });
        verify(client, only()).parseScheduleIntent(message, start.toLocalDate(), null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-30", "45", "30.9", "3000000000"})
    void 올바르지_않은_선택값은_분석이나_저장_전에_거절한다(String minutes) throws Exception {
        mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"공부\",\"durationOverrideMinutes\":" + minutes + "}"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(client, calendar);
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).isEmpty();
    }

    @Test
    void 소요_시간을_선택해도_필수_날짜와_제외_날짜의_충돌을_허용하지_않는다() throws Exception {
        String message = "10월 24일에만 공부하고 이번 주말은 빼줘";
        var saturday = LocalDate.of(2026, 10, 24);
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, null, saturday, null, null, null, null, null,
            message, true, false, null, null, null, null, Set.of(), List.of(new ScopedExclusion(
                ScopedExclusion.Scope.THIS_WEEK, List.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), null)), Set.of());
        when(client.parseScheduleIntent(eq(message), any(), isNull())).thenReturn(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw));
        mvc.perform(post("/tasks/natural-language").header("Authorization", 토큰()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(java.util.Map.of("message", message, "durationOverrideMinutes", 90))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.reasonCode").value("REQUIRED_DATE_EXCLUDED"));
        assertThat(tasks.findAllByUserIdOrderByCreatedAtDesc(user.getId())).isEmpty();
        verifyNoInteractions(calendar);
    }

    private String 토큰() { return "Bearer " + jwt.generateAccessToken(user.getEmail()); }
}
