package me.timetablescheduler.domain.llm.external;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import me.timetablescheduler.domain.llm.config.OpenAiProperties;
import me.timetablescheduler.domain.llm.dto.*;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.global.exception.LlmException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

class OpenAiScheduleIntentTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final LocalDate date = LocalDate.of(2026, 12, 17);
    private MockRestServiceServer server;
    private OpenAiClient client;

    @BeforeEach
    void 네트워크_대역을_준비한다() {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new OpenAiClient(new OpenAiProperties("test-only-key", "test-model", "https://openai.test/v1"), mapper, builder);
    }

    @ParameterizedTest
    @EnumSource(value = ScheduleIntent.class, names = {"CLARIFY", "UNSUPPORTED"})
    void 생성_외_의도는_신규_조건없이_구분하고_한번만_호출한다(ScheduleIntent intent) {
        server.expect(requestTo("https://openai.test/v1/responses"))
            .andExpect(jsonPath("$.store").value(false))
            .andExpect(jsonPath("$.model").value("test-model"))
            .andExpect(jsonPath("$.text.format.strict").value(true))
            .andExpect(jsonPath("$.text.format.schema.additionalProperties").value(false))
            .andExpect(jsonPath("$.text.format.schema.required").value(org.hamcrest.Matchers.containsInAnyOrder("intent", "createTask", "reschedule")))
            .andRespond(withSuccess(응답("{\"intent\":\"" + intent + "\",\"createTask\":null,\"reschedule\":null}"), MediaType.APPLICATION_JSON));
        var result = client.parseScheduleIntent("독서 모임을 30분 늦춰줘", date, null);
        assertThat(result.intent()).isEqualTo(intent);
        assertThat(result.createTask()).isNull();
        assertThat(result.reschedule()).isNull();
        server.verify();
    }

    @Test
    void 변경_의도는_기존_일정과_새_시각을_분리해_해석한다() {
        String raw = """
            {"intent":"RESCHEDULE","createTask":null,"reschedule":{
              "target":{"title":"독서 모임","date":"2026-12-18","startTime":null},
              "change":{"date":null,"startTime":"20:00","relativeMinutes":null},
              "ambiguousDate":null
            }}
            """;
        server.expect(requestTo("https://openai.test/v1/responses"))
            .andExpect(jsonPath("$.text.format.schema.properties.reschedule.required")
                .value(org.hamcrest.Matchers.containsInAnyOrder("target", "change", "ambiguousDate")))
            .andExpect(jsonPath("$.text.format.schema.properties.reschedule.properties.target.required")
                .value(org.hamcrest.Matchers.containsInAnyOrder("title", "date", "startTime")))
            .andExpect(jsonPath("$.text.format.schema.properties.reschedule.properties.change.required")
                .value(org.hamcrest.Matchers.containsInAnyOrder("date", "startTime", "relativeMinutes")))
            .andExpect(request -> {
                String instructions = ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString();
                assertThat(instructions).contains("target은 기존 확정 일정을 찾는 조건", "change는 옮길 목적지 조건",
                    "target.date=내일", "change.date=내일", "ambiguousDate=내일");
            })
            .andRespond(withSuccess(응답(raw), MediaType.APPLICATION_JSON));

        var result = client.parseScheduleIntent("내일 있는 독서 모임을 저녁 8시로 바꿔줘", date, null);

        assertThat(result.intent()).isEqualTo(ScheduleIntent.RESCHEDULE);
        assertThat(result.createTask()).isNull();
        assertThat(result.reschedule().target().title()).isEqualTo("독서 모임");
        assertThat(result.reschedule().target().date()).isEqualTo(LocalDate.of(2026, 12, 18));
        assertThat(result.reschedule().change().startTime()).hasToString("20:00");
        assertThat(result.reschedule().ambiguousDate()).isNull();
        server.verify();
    }

    @Test
    void 날짜_역할이_애매하면_날짜를_대상이나_목적지에_억지로_넣지_않는다() {
        String raw = """
            {"intent":"RESCHEDULE","createTask":null,"reschedule":{
              "target":{"title":"독서 모임","date":null,"startTime":null},
              "change":{"date":null,"startTime":"20:00","relativeMinutes":null},
              "ambiguousDate":"2026-12-18"
            }}
            """;
        server.expect(requestTo("https://openai.test/v1/responses"))
            .andRespond(withSuccess(응답(raw), MediaType.APPLICATION_JSON));

        var result = client.parseScheduleIntent("내일 독서 모임 저녁 8시로 바꿔줘", date, null);

        assertThat(result.reschedule().target().date()).isNull();
        assertThat(result.reschedule().change().date()).isNull();
        assertThat(result.reschedule().ambiguousDate()).isEqualTo(LocalDate.of(2026, 12, 18));
        server.verify();
    }

    @Test
    void 신규_조건은_기존_필드를_보존한_객체로_해석한다() {
        var raw = new ParsedTaskResponse("독서", TaskCategory.PERSONAL, 120, null, null, null, null, null, null, "독서 2시간");
        server.expect(requestTo("https://openai.test/v1/responses"))
            .andRespond(withSuccess(응답(mapper.writeValueAsString(new ScheduleIntentResponse(ScheduleIntent.CREATE, raw))), MediaType.APPLICATION_JSON));
        var result = client.parseScheduleIntent("독서 2시간", date, null);
        assertThat(result.intent()).isEqualTo(ScheduleIntent.CREATE);
        assertThat(result.createTask().title()).isEqualTo("독서");
        assertThat(result.createTask().durationMinutes()).isEqualTo(120);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "{\"intent\":\"UNKNOWN\",\"createTask\":null,\"reschedule\":null}",
        "{\"intent\":\"CREATE\",\"createTask\":null,\"reschedule\":null}",
        "{\"intent\":\"RESCHEDULE\",\"createTask\":null,\"reschedule\":null}",
        "{\"intent\":\"RESCHEDULE\",\"createTask\":{},\"reschedule\":null}",
        "{\"intent\":\"RESCHEDULE\",\"createTask\":null,\"reschedule\":{\"target\":{\"title\":\"독서\",\"date\":\"2026-12-18\",\"startTime\":null},\"change\":{\"date\":\"2026-12-19\",\"startTime\":null,\"relativeMinutes\":30},\"ambiguousDate\":null}}",
        "{\"intent\":\"RESCHEDULE\",\"createTask\":null,\"reschedule\":{\"target\":{\"title\":\"독서\",\"date\":\"2026-02-30\",\"startTime\":null},\"change\":{\"date\":null,\"startTime\":null,\"relativeMinutes\":null},\"ambiguousDate\":null}}",
        "{\"intent\":\"RESCHEDULE\",\"createTask\":null,\"reschedule\":{\"target\":{\"title\":\"독서\",\"date\":\"2026-12-18\",\"startTime\":null},\"change\":{\"date\":null,\"startTime\":\"25:00\",\"relativeMinutes\":null},\"ambiguousDate\":\"2026-12-18\"}}"})
    void 누락되거나_알수없거나_혼합된_응답은_생성으로_우회하지_않는다(String raw) {
        server.expect(requestTo("https://openai.test/v1/responses"))
            .andRespond(withSuccess(응답(raw), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.parseScheduleIntent("독서 모임을 옮겨줘", date, null))
            .isInstanceOf(LlmException.class);
        server.verify();
    }

    private String 응답(String text) {
        return mapper.writeValueAsString(Map.of("output", List.of(Map.of("content", List.of(Map.of("text", text))))));
    }
}
