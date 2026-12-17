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
    @EnumSource(value = ScheduleIntent.class, names = {"RESCHEDULE", "CLARIFY", "UNSUPPORTED"})
    void 생성_외_의도는_신규_조건없이_구분하고_한번만_호출한다(ScheduleIntent intent) {
        server.expect(requestTo("https://openai.test/v1/responses"))
            .andExpect(jsonPath("$.store").value(false))
            .andExpect(jsonPath("$.model").value("test-model"))
            .andExpect(jsonPath("$.text.format.strict").value(true))
            .andExpect(jsonPath("$.text.format.schema.additionalProperties").value(false))
            .andExpect(jsonPath("$.text.format.schema.required").value(org.hamcrest.Matchers.containsInAnyOrder("intent", "createTask")))
            .andRespond(withSuccess(응답("{\"intent\":\"" + intent + "\",\"createTask\":null}"), MediaType.APPLICATION_JSON));
        var result = client.parseScheduleIntent("독서 모임을 30분 늦춰줘", date, null);
        assertThat(result.intent()).isEqualTo(intent);
        assertThat(result.createTask()).isNull();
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
    @ValueSource(strings = {"{}", "null", "{\"intent\":\"UNKNOWN\",\"createTask\":null}",
        "{\"intent\":\"CREATE\",\"createTask\":null}", "{\"intent\":\"RESCHEDULE\"}",
        "{\"intent\":\"RESCHEDULE\",\"createTask\":{},\"extra\":true}",
        "{\"intent\":\"RESCHEDULE\",\"createTask\":{\"title\":\"잘못된_신규_조건\"}}"})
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
