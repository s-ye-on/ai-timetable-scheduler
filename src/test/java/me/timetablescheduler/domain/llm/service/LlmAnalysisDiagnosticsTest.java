package me.timetablescheduler.domain.llm.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import me.timetablescheduler.domain.llm.config.OpenAiProperties;
import me.timetablescheduler.domain.llm.dto.LlmParseRequest;
import me.timetablescheduler.domain.llm.external.OpenAiClient;
import me.timetablescheduler.global.exception.ApiExceptionHandler;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.LlmException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(OutputCaptureExtension.class)
class LlmAnalysisDiagnosticsTest {
    private static final String INPUT = "비공개입력표식";
    private static final String MODEL_TEXT = "비공개모델응답표식";
    private static final String STUB_KEY = "diagnostics-test-key";
    private static final String URL = "https://openai.test/v1/responses";
    private final ObjectMapper mapper = new ObjectMapper();
    private MockRestServiceServer server;
    private LlmParsingService service;

    @BeforeEach
    void 테스트_준비() {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        var client = new OpenAiClient(new OpenAiProperties(STUB_KEY, "stub", "https://openai.test/v1"), mapper, builder);
        service = new LlmParsingService(client, Clock.fixed(Instant.parse("2026-12-14T01:00:00Z"), ZoneId.of("Asia/Seoul")));
    }

    @Test
    void 빈_입력은_모델_호출_전에_한_번만_기록한다(CapturedOutput output) {
        실패_확인(" ", "INPUT", ExceptionCode.INVALID_LLM_PARSE_REQUEST, null, output);
    }

    @Test
    void 외부_호출_실패는_응답_본문을_남기지_않는다(CapturedOutput output) {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body(MODEL_TEXT));
        실패_확인(INPUT, "OPENAI_CALL", ExceptionCode.OPENAI_API_FAILED, null, output);
    }

    @Test
    void 잘못된_모델_JSON은_통신_실패와_구분한다(CapturedOutput output) {
        모델_응답("{" + MODEL_TEXT);
        실패_확인(INPUT, "MODEL_RESPONSE", ExceptionCode.INVALID_LLM_PARSE_RESULT, null, output);
    }

    @Test
    void 요청_구성_실패는_모델_응답을_받은_것으로_기록하지_않는다(CapturedOutput output) {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        var client = new OpenAiClient(new OpenAiProperties(STUB_KEY, null, "https://openai.test/v1"), mapper, builder);
        service = new LlmParsingService(client, Clock.systemUTC());
        실패_확인(INPUT, "OPENAI_CALL", ExceptionCode.INVALID_LLM_PARSE_RESULT, null, output);
    }

    @Test
    void 기간이_지정된_요일_제외는_원문_검사에서_기존_세부_사유를_남긴다(CapturedOutput output) {
        모델_응답(활동_JSON());
        실패_확인("시험 기간 주말만 빼고 " + INPUT, "SOURCE_VALIDATION",
            ExceptionCode.LLM_CLARIFICATION_REQUIRED, "SCOPED_WEEKDAY_EXCLUSION_UNSUPPORTED", output);
    }

    @Test
    void 필수_토요일과_주말_제외가_충돌하면_확인_사유_원문을_남기지_않는다(CapturedOutput output) {
        모델_응답(mapper.writeValueAsString(Map.of("title", MODEL_TEXT, "category", "PERSONAL",
            "preferredDayOfWeek", "SATURDAY", "dateRequired", true, "timeRequired", false,
            "excludedDaysOfWeek", List.of("SATURDAY", "SUNDAY"), "scopedExclusions", List.of(), "clarificationReason", "모델질문표식")));
        실패_확인("토요일에만 가능하고 주말은 빼고 " + INPUT, "SOURCE_VALIDATION",
            ExceptionCode.LLM_CLARIFICATION_REQUIRED, "REQUIRED_DATE_EXCLUDED", output);
        assertThat(output.getAll()).doesNotContain("모델질문표식");
    }

    @Test
    void 상대_날짜가_둘이면_정규화_단계에서_실패한다(CapturedOutput output) {
        모델_응답(활동_JSON());
        실패_확인("내일 모레 " + INPUT, "NORMALIZATION", ExceptionCode.LLM_CLARIFICATION_REQUIRED, null, output);
    }

    @Test
    void 긴_원문은_모델_JSON_오류와_같은_코드여도_최종_검사로_기록한다(CapturedOutput output) {
        모델_응답(활동_JSON());
        실패_확인(INPUT.repeat(100), "FINAL_VALIDATION", ExceptionCode.INVALID_LLM_PARSE_RESULT, null, output);
    }

    @Test
    void 정상_분석은_실패_로그를_남기지_않는다(CapturedOutput output) {
        모델_응답(활동_JSON());
        assertThat(service.parseTask(new LlmParseRequest(INPUT)).title()).isEqualTo(MODEL_TEXT);
        assertThat(output.getAll()).doesNotContain("llm_analysis_failed", INPUT, MODEL_TEXT, STUB_KEY);
        server.verify();
    }

    @Test
    void 예기치_않은_예외는_메시지를_기록하지_않고_원래_예외를_전달한다(CapturedOutput output) {
        var client = mock(OpenAiClient.class);
        var failure = new IllegalStateException(MODEL_TEXT);
        when(client.parseTask(any(), any())).thenThrow(failure);
        var parser = new LlmParsingService(client, Clock.systemUTC());
        assertThat(assertThrows(IllegalStateException.class, () -> parser.parseTask(new LlmParseRequest(INPUT))))
            .isSameAs(failure);
        assertThat(output.getAll()).containsOnlyOnce("llm_analysis_failed stage=OPENAI_CALL errorCode=UNEXPECTED reasonCode=NONE")
            .doesNotContain(INPUT, MODEL_TEXT);
    }

    private String 활동_JSON() {
        return mapper.writeValueAsString(Map.of("title", MODEL_TEXT, "category", "PERSONAL",
            "dateRequired", false, "timeRequired", false, "excludedDaysOfWeek", List.of(), "scopedExclusions", List.of()));
    }

    private void 모델_응답(String text) {
        var body = Map.of("output", List.of(Map.of("content", List.of(Map.of("text", text)))));
        server.expect(requestTo(URL)).andRespond(withSuccess(mapper.writeValueAsString(body), MediaType.APPLICATION_JSON));
    }

    private void 실패_확인(String input, String stage, ExceptionCode code, String reason, CapturedOutput output) {
        var exception = assertThrows(LlmException.class, () -> service.parseTask(new LlmParseRequest(input)));
        var response = new ApiExceptionHandler().handleApiException(exception, new MockHttpServletRequest("POST", "/tasks/natural-language"));
        assertThat(response.getStatusCode()).isEqualTo(code.getStatus());
        assertThat(response.getBody().code()).isEqualTo(code.name());
        assertThat(response.getBody().reasonCode()).isEqualTo(reason);
        server.verify();

        String logs = output.getAll();
        var events = logs.lines().filter(line -> line.contains("llm_analysis_failed")).toList();
        assertThat(events).singleElement().asString().matches(".*llm_analysis_failed stage=" + stage
            + " errorCode=" + code.name() + " reasonCode=" + Pattern.quote(reason == null ? "NONE" : reason)
            + " analysisVersion=\\S+ elapsedMs=\\d+$");
        assertThat(logs).doesNotContain(INPUT, MODEL_TEXT, STUB_KEY, "Business Exception 발생", "OpenAI API 호출 실패", "OpenAI 응답 파싱 실패");
    }
}
