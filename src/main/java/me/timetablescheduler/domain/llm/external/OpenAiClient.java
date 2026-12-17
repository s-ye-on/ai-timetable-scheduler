package me.timetablescheduler.domain.llm.external;

import java.time.DayOfWeek;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import me.timetablescheduler.domain.llm.config.OpenAiProperties;
import me.timetablescheduler.domain.llm.dto.ParsedTaskResponse;
import me.timetablescheduler.domain.llm.dto.ScheduleIntent;
import me.timetablescheduler.domain.llm.dto.ScheduleIntentResponse;
import me.timetablescheduler.domain.llm.dto.ScopedExclusion;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.LlmException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static java.util.Map.entry;

@Component
public class OpenAiClient {
	private static final String DEFAULT_BASE_URL = "https://api.openai.com/v1";
	private static final String RESPONSES_PATH = "/responses";
	private static final String SEOUL_ZONE_ID = "Asia/Seoul";
	private static final List<String> WEEKDAYS = List.of(DayOfWeek.values()).stream().map(DayOfWeek::name).toList();

	private final OpenAiProperties properties;
	private final ObjectMapper objectMapper;
	private final RestClient restClient;

	/// todo :
	/// OpenAiClient를 interface로 분리
	/// OpenAiClient 구현체 생성, FakeLlmClient 생성
	/// 테스트에서는 FakeOpenAiClient 구현체 사용
	protected OpenAiClient() {
		this.properties = null;
		this.objectMapper = null;
		this.restClient = null;
	}

	@Autowired
	public OpenAiClient(
		OpenAiProperties properties,
		ObjectMapper objectMapper,
		RestClient.Builder restClientBuilder
	) {
		this.properties = properties;
		this.objectMapper = objectMapper;
		this.restClient = restClientBuilder
			.baseUrl(normalizeBaseUrl(properties.baseUrl()))
			.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
			.defaultHeader(HttpHeaders.CONTENT_TYPE, "application/json")
			.build();
	}

	public ParsedTaskResponse parseTask(String message) {
		return parseTask(message, LocalDate.now(ZoneId.of(SEOUL_ZONE_ID)));
	}

	public ParsedTaskResponse parseTask(String message, LocalDate requestDate) {
		String responseBody;
		try {
			responseBody = restClient.post()
				.uri(RESPONSES_PATH)
				.body(createRequestBody(message, requestDate))
				.retrieve()
				.body(String.class);

		} catch (LlmException exception) {
			throw exception;
		} catch (RestClientException exception) {
			throw new LlmException(ExceptionCode.OPENAI_API_FAILED);
		} catch (Exception exception) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}

		try {
			String outputText = extractOutputText(responseBody);
			JsonNode parsed = objectMapper.readTree(outputText);
			validateExcludedDays(parsed.path("excludedDaysOfWeek"));
			validateScopedExclusions(parsed.path("scopedExclusions"));
			return objectMapper.treeToValue(parsed, ParsedTaskResponse.class);
		} catch (LlmException exception) {
			throw exception;
		} catch (Exception exception) {
			throw new InvalidModelResponse();
		}
	}

	/** 새 일정 생성과 기존 일정 변경·미지원 요청을 단일 모델 호출로 분류한다. */
	public ScheduleIntentResponse parseScheduleIntent(
		String message,
		LocalDate requestDate,
		ScheduleIntent requestedOperation
	) {
		String responseBody;
		try {
			responseBody = restClient.post()
				.uri(RESPONSES_PATH)
				.body(createScheduleIntentRequestBody(message, requestDate, requestedOperation))
				.retrieve()
				.body(String.class);
		} catch (LlmException exception) {
			throw exception;
		} catch (RestClientException exception) {
			throw new LlmException(ExceptionCode.OPENAI_API_FAILED);
		} catch (Exception exception) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}

		try {
			JsonNode parsed = objectMapper.readTree(extractOutputText(responseBody));
			validateScheduleIntentResponse(parsed);
			return objectMapper.treeToValue(parsed, ScheduleIntentResponse.class);
		} catch (LlmException exception) {
			throw exception;
		} catch (Exception exception) {
			throw new InvalidModelResponse();
		}
	}

	/** 응답 수신 이후의 오류를 구분하되, 외부 API 오류 계약은 유지한다. */
	public static final class InvalidModelResponse extends LlmException {
		private InvalidModelResponse() {
			super(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}
	}

	private void validateExcludedDays(JsonNode days) {
		if (!days.isArray()) {
			throw new InvalidModelResponse();
		}
		for (JsonNode day : days) {
			if (!day.isString() || !WEEKDAYS.contains(day.asString())) {
				throw new InvalidModelResponse();
			}
		}
	}

	private void validateScheduleIntentResponse(JsonNode response) {
		if (!response.isObject() || response.size() != 3
			|| !response.has("intent") || !response.has("createTask") || !response.has("reschedule")
			|| !response.path("intent").isString()) {
			throw new InvalidModelResponse();
		}

		ScheduleIntent intent;
		try {
			intent = ScheduleIntent.valueOf(response.path("intent").asString());
		} catch (IllegalArgumentException exception) {
			throw new InvalidModelResponse();
		}

		JsonNode createTask = response.path("createTask");
		JsonNode reschedule = response.path("reschedule");
		if (intent == ScheduleIntent.CREATE) {
			if (!reschedule.isNull()) throw new InvalidModelResponse();
			validateParsedTaskObject(createTask);
			return;
		}
		if (!createTask.isNull()) throw new InvalidModelResponse();
		if (intent == ScheduleIntent.RESCHEDULE) {
			validateRescheduleAnalysis(reschedule);
			return;
		}
		if (!reschedule.isNull()) throw new InvalidModelResponse();
	}

	private void validateRescheduleAnalysis(JsonNode analysis) {
		if (!analysis.isObject() || analysis.size() != 3
			|| !analysis.has("target") || !analysis.has("change") || !analysis.has("ambiguousDate")) {
			throw new InvalidModelResponse();
		}
		JsonNode target = analysis.path("target");
		JsonNode change = analysis.path("change");
		if (!target.isObject() || target.size() != 3
			|| !target.has("title") || !target.has("date") || !target.has("startTime")) {
			throw new InvalidModelResponse();
		}
		if (!change.isObject() || change.size() != 3
			|| !change.has("date") || !change.has("startTime") || !change.has("relativeMinutes")) {
			throw new InvalidModelResponse();
		}
		validateNullableTitle(target.path("title"));
		validateNullableDate(target.path("date"));
		validateNullableTime(target.path("startTime"));
		validateNullableDate(change.path("date"));
		validateNullableTime(change.path("startTime"));
		validateRelativeMinutes(change.path("relativeMinutes"));
		validateNullableDate(analysis.path("ambiguousDate"));

		if (!change.path("relativeMinutes").isNull()
			&& (!change.path("date").isNull() || !change.path("startTime").isNull())) {
			throw new InvalidModelResponse();
		}
		if (!analysis.path("ambiguousDate").isNull()
			&& (!target.path("date").isNull() || !change.path("date").isNull())) {
			throw new InvalidModelResponse();
		}
		if (!analysis.path("ambiguousDate").isNull() && !change.path("relativeMinutes").isNull()) {
			throw new InvalidModelResponse();
		}
	}

	private void validateNullableTitle(JsonNode value) {
		if (!value.isNull() && (!value.isString() || value.asString().isBlank() || value.asString().length() > 100)) {
			throw new InvalidModelResponse();
		}
	}

	private void validateNullableDate(JsonNode value) {
		if (value.isNull()) return;
		if (!value.isString()) throw new InvalidModelResponse();
		try {
			LocalDate date = LocalDate.parse(value.asString());
			if (date.getYear() < 1 || date.getYear() > 9999) throw new InvalidModelResponse();
		} catch (DateTimeException exception) {
			throw new InvalidModelResponse();
		}
	}

	private void validateNullableTime(JsonNode value) {
		if (value.isNull()) return;
		if (!value.isString()) throw new InvalidModelResponse();
		try {
			LocalTime time = LocalTime.parse(value.asString());
			if (time.getSecond() != 0 || time.getNano() != 0) throw new InvalidModelResponse();
		} catch (DateTimeException exception) {
			throw new InvalidModelResponse();
		}
	}

	private void validateRelativeMinutes(JsonNode value) {
		if (value.isNull()) return;
		if (!value.isInt() || value.asInt() == 0) {
			throw new InvalidModelResponse();
		}
	}

	@SuppressWarnings("unchecked")
	private void validateParsedTaskObject(JsonNode parsed) {
		Map<String, Object> schema = createParsedTaskResponseSchema();
		Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
		if (!parsed.isObject() || parsed.size() != properties.size()
			|| properties.keySet().stream().anyMatch(field -> !parsed.has(field))) {
			throw new InvalidModelResponse();
		}
		validateExcludedDays(parsed.path("excludedDaysOfWeek"));
		validateScopedExclusions(parsed.path("scopedExclusions"));
	}

	private void validateScopedExclusions(JsonNode exclusions) {
		if (!exclusions.isArray()) throw new InvalidModelResponse();
		for (JsonNode exclusion : exclusions) {
			if (!exclusion.isObject() || exclusion.size() != 3 || !exclusion.path("scope").isString()
				|| !exclusion.has("date") || !(exclusion.path("date").isString() || exclusion.path("date").isNull())
				|| exclusion.path("date").isString() && !exclusion.path("date").asString().matches("\\d{4}-\\d{2}-\\d{2}")) {
				throw new InvalidModelResponse();
			}
			validateExcludedDays(exclusion.path("daysOfWeek"));
		}
	}

	private Map<String, Object> createRequestBody(String message, LocalDate requestDate) {
		return Map.of(
			"model", properties.model(),
			"instructions", createInstructions(requestDate),
			"input", message,
			"store", false,
			"text", Map.of("format", createResponseFormat())
		);
	}

	private Map<String, Object> createScheduleIntentRequestBody(
		String message,
		LocalDate requestDate,
		ScheduleIntent requestedOperation
	) {
		return Map.of(
			"model", properties.model(),
			"instructions", createScheduleIntentInstructions(requestDate, requestedOperation),
			"input", message,
			"store", false,
			"text", Map.of("format", createScheduleIntentResponseFormat())
		);
	}

	private String createScheduleIntentInstructions(LocalDate requestDate, ScheduleIntent requestedOperation) {
		String requestedHint = requestedOperation == null ? "없음" : requestedOperation.name();
		return createInstructions(requestDate, 18, 18) + """

			이번 호출의 최상위 JSON 계약은 위의 기존 단일 Task 형식을 대체합니다. 최상위에는 intent, createTask, reschedule만 넣으세요.
			- CREATE: 새 할 일을 추가하거나 새 일정 추천을 요청합니다. createTask에는 위의 18개 필드를 모두 넣고 reschedule은 null입니다.
			- RESCHEDULE: 이미 확정한 일정의 날짜·시각을 바꾸거나 옮기려는 요청입니다. createTask는 null이고 reschedule에는 대상과 변경 조건을 넣습니다.
			- CLARIFY: 새 일정 생성인지 기존 일정 변경인지 문장만으로 안전하게 구분할 수 없습니다. createTask와 reschedule은 null입니다.
			- UNSUPPORTED: 취소·삭제·조회·여러 작업을 한 번에 요청하는 등 이번 생성/변경 안내 범위 밖의 요청입니다. createTask와 reschedule은 null입니다.
			- 반복·필수 조건 누락·조건 모순처럼 새 일정 생성 안에서 기존 검증이 필요한 문제는 CREATE로 분류하고, createTask의 clarificationReason과 조건 필드에 그대로 표현하세요.
			- 클라이언트 힌트는 %s 입니다. 이 힌트는 이전 CLARIFY 뒤 사용자가 새 일정 생성을 선택했다는 보조 정보입니다. 원문이 명시적으로 RESCHEDULE 또는 UNSUPPORTED이면 힌트로 바꾸지 마세요.
			- 새 일정 생성인지 기존 일정 변경인지 문장만으로 모호하면 힌트가 없을 때는 CLARIFY, 힌트가 CREATE일 때는 CREATE로 분류하세요. CREATE로 분류해도 필수 조건 누락·모순·미지원 조건은 createTask의 기존 검증 경로에 남겨야 합니다.
			- 원문에 없는 일정 식별자, 날짜·시각, 활동, 조건을 생성하지 마세요. 두 의도가 함께 있거나 서로 모순되면 CREATE로 추측하지 말고 CLARIFY 또는 UNSUPPORTED를 선택하세요.
			- RESCHEDULE의 target은 기존 확정 일정을 찾는 조건입니다. title은 원문에 나온 기존 일정 이름만 넣고, 없으면 null로 둡니다. target.date와 target.startTime은 기존 일정의 날짜·시각을 명시했을 때만 넣습니다.
			- RESCHEDULE의 change는 옮길 목적지 조건입니다. change.date와 change.startTime은 새 날짜·시각을 명시했을 때만 넣습니다. "30분 늦춰"처럼 기존 시작 시각에서 앞당기거나 늦추는 요청은 change.relativeMinutes만 사용하며, 늦추기는 양수, 앞당기기는 음수입니다.
			- 기존 일정 날짜인지 목적지 날짜인지 한 날짜의 역할을 확정할 수 없으면 ambiguousDate에 그 날짜만 넣고 target.date와 change.date는 null로 둡니다. 사용자가 화면에서 의미를 선택합니다. 상대 이동에서는 명백히 기존 일정을 가리키는 날짜만 target.date에 넣습니다. 목적지 날짜와 상대 이동이 한 요청에 함께 있거나 상대 이동에서 날짜 역할이 불명확하면 UNSUPPORTED로 분류하세요.
			- RESCHEDULE에서 target, change, ambiguousDate는 항상 키를 넣습니다. target과 change의 각 키도 항상 넣고, 원문에 없는 값은 null입니다. createTask는 null입니다.
			- "내일 있는 독서 모임을 저녁 8시로 바꿔줘"는 target.title=독서 모임, target.date=내일, change.startTime=20:00, change.date=null입니다.
			- "독서 모임을 내일 저녁 8시로 옮겨줘"는 target.title=독서 모임, target.date=null, change.date=내일, change.startTime=20:00입니다.
			- "내일 독서 모임 저녁 8시로 바꿔줘"는 RESCHEDULE이고 ambiguousDate=내일입니다. target.date와 change.date를 임의로 채우지 마세요.
			- "내일 영어 공부 두 시간"은 CREATE, "독서 모임 저녁 8시로 해줘"는 힌트가 없으면 CLARIFY·CREATE 힌트면 CREATE입니다.
			""".formatted(requestedHint);
	}

	private String createInstructions(LocalDate requestDate) {
		return createInstructions(requestDate, 17, 16);
	}

	private String createInstructions(LocalDate requestDate, int categoryExampleFieldCount, int exampleFieldCount) {
		LocalDate saturday = ScopedExclusion.saturdayOfWeekAfterNext(requestDate);
		return """
			당신은 한국어 자연어 일정 요청을 구조화된 JSON으로 변환하는 파서입니다.
			오늘 날짜는 Asia/Seoul 기준 %s 입니다.
			"오늘", "내일", "이번 주", "다음 주" 같은 상대 날짜는 이 날짜를 기준으로 해석하세요.

			규칙:
			- 추천 시간 자체를 결정하지 마세요. 사용자가 말한 조건만 추출하세요.
			- 주는 월요일부터 일요일입니다. 상대 날짜의 최종 계산은 Java가 같은 기준 날짜로 수행합니다.
			- 단독 요일과 "이번 주 목요일", "다음 주 월요일"은 preferredDayOfWeek로 추출하고 preferredDate는 null로 두세요. 반복 의미가 아닙니다.
			- "이번 주 안에"처럼 허용 기간을 명시하면 해당 주 월요일~일요일을 preferredDateRange로 추출하고 요일 선호는 별도로 보존하세요.
			- "다음 주 월요일"이라는 특정 날짜 표현만으로 preferredDateRange를 추가하지 마세요.
			- "모레 오후에"는 선호 날짜와 시간대입니다. "그날 안에만" 같은 별도 기간 제한이 없다면 하루짜리 preferredDateRange로 바꾸지 마세요.
			- preferredDateRange는 그 자체로 반드시 지킬 허용 기간입니다. 기간의 필수 여부를 dateRequired로 표현하지 마세요.
			- "2일부터 5일 사이에만"처럼 기간만 있으면 preferredDate/preferredDayOfWeek는 null, dateRequired=false입니다. 이 경우에도 허용 기간은 필수입니다.
			- "4일이면 좋겠고 2일부터 5일 안에"는 선호 날짜와 필수 기간을 함께 추출합니다. 실제 "4일 하루 안에"라는 제한은 하루짜리 기간으로 보존하세요.
			- "11월 4일 오후에만"의 '만'은 오후에만 적용됩니다. dateRequired=false, timeRequired=true이며, "11월 4일에만 오후에"는 반대로 true/false입니다.
			- 초 단위 시작 시각은 일반·필수 요청 모두 미지원입니다. 초를 절삭하거나 자동 변환하지 말고 clarificationReason="초 단위 시작 시간은 지원하지 않아요. 분 단위로 입력해 주세요."로 안내하세요.
			- "월/화 중 하루" 같은 복수 요일 선택은 미지원입니다. 연속 기간으로 바꾸지 말고 확인을 요청하세요.
			- 명시적으로 제외한 요일은 excludedDaysOfWeek에 추출하세요. "주말 빼고"는 SATURDAY와 SUNDAY, "평일 제외"는 MONDAY부터 FRIDAY, "수요일은 빼줘"는 WEDNESDAY입니다. 제외는 항상 지키는 조건이며 dateRequired 또는 선호 날짜·요일을 추가할 근거가 아닙니다.
			- "주말 빼고 이번 주 안에 공부"는 excludedDaysOfWeek=[SATURDAY,SUNDAY]와 이번 주의 preferredDateRange를 함께 추출합니다.
			- "이번 주말만 빼고 공부"는 excludedDaysOfWeek=[], scopedExclusions=[{"scope":"THIS_WEEK","daysOfWeek":["SATURDAY","SUNDAY"],"date":null}]입니다. 제외 범위를 별도의 선호 날짜나 허용 기간으로 복사하지 마세요.
			- "다음 주 화요일은 빼고 운동"은 NEXT_WEEK와 TUESDAY를 같은 항목에 두세요. "2026-12-31은 빼고 독서"는 scope=DATE, daysOfWeek=[], date="2026-12-31"입니다. 원문에 없는 연월일을 추정하지 마세요.
			- "다다음 주말만 빼고"라고 하면 기준일로 정해진 토요일(%s)과 일요일(%s)을 각각 scope=DATE, daysOfWeek=[]로 추출하세요. 이 제외만으로 마감·허용 기간·선호 날짜·매주 제외 요일을 만들지 마세요.
			- 같은 제외 조건을 요일과 기간 한정 제외에 중복 기록하지 마세요. 일반 제외 조건과 기간 한정 제외 조건을 별도로 명시하면 둘 다 보존합니다. 경계를 알 수 없는 기간이나 범위 전체의 제외는 확인을 요청하세요.
			- 지원하는 제외 조건을 모두 추출했다면 그 조건만을 이유로 추가 확인을 요청하지 마세요.
			- 활동명이나 인용 제목의 "주말", "평일", "빼고"는 일정 제외와 구분하세요. 단일 일정인지 반복·분배 요청인지 실제로 모호하면 clarificationReason으로 확인하며, "씩" 자체만으로 반복을 확정하지 마세요.
			- "한 시간 뒤에 공부할래", "한 시간 뒤부터 공부할래"처럼 활동을 시작하려는 요청은 relativeStartMode=EXACT, startOffsetMinutes=60입니다. '부터'라는 단어만으로 최소 시작 조건이라고 판단하지 마세요.
			- "한 시간 뒤부터 가능한 공부 시간 추천해 줘", "한 시간 뒤부터는 시간이 가능해"처럼 가용 시간의 하한을 뜻하면 relativeStartMode=NOT_BEFORE입니다. 현재 미지원이므로 clarificationReason으로 안내하고 EXACT로 바꾸지 마세요.
			- 상대 간격과 활동 소요 시간은 별개입니다. "한 시간 뒤에 공부 2시간"은 startOffsetMinutes=60, durationMinutes=120입니다. "한 시간 반 뒤에"의 간격은 90분입니다.
			- 상대 날짜·시각 계산은 Java가 요청 기준 Clock으로 수행합니다. 상대 요청에 preferredStartTime을 만들어 넣지 마세요. 별도 날짜·요일·허용 기간·마감 조건은 보존하고, 활동명이 없으면 기존처럼 title=null로 확인하세요.
			- EXACT 상대 요청은 계산된 날짜와 시각을 모두 필수로 고정합니다. 모호한 시작 의도나 상대 간격은 추측하지 말고 clarificationReason으로 확인하세요.
			- 활동명 속 "30초 영상 편집", "월/화 수업자료 복습", "뒤풀이 준비"는 위 미지원 일정 조건과 구분하세요.
			- "오늘 밤 한 시"는 01:00으로 추출하세요. 요청 시각 이후의 날짜 선택은 Java가 담당합니다. 밤을 EVENING으로 강제하지 마세요.
			- "매주", "매일" 등의 반복 일정은 현재 미지원이므로 clarificationReason으로 안내하세요.
			- 활동명은 날짜·시간의 구체성과 별개로 추출하세요. "공부", "과제"처럼 포괄적인 활동도 유효한 제목입니다.
			- "공부하고 싶어", "과제할 시간"에도 활동이 있습니다. 과목명·과제명이 없다는 이유로 title을 null로 만들지 마세요.
			- 활동 자체가 없는 날짜·시각 요청에서만 title과 category를 null로 두고 활동명을 확인하세요. 없는 활동을 지어내지는 마세요.
			- category는 허용하는 활동의 목록이 아니라 일정을 정리하기 위한 내부 분류입니다. 영화 감상·운동·독서 등 일반적인 활동도 정상 요청입니다.
			- STUDY는 수업 복습·시험 대비 등 학습, ASSIGNMENT는 과제·제출물 완성, APPOINTMENT는 다른 사람과의 만남·약속·예약된 모임이 주된 목적입니다.
			- PERSONAL은 영화 감상·운동·취미 독서·휴식 등 일반 개인 활동을 포함합니다. 개인 업무에만 한정하지 마세요.
			- 활동이 명확한 일반 개인 일정은 다른 세 분류에 해당하지 않는다는 이유로 category를 null로 만들지 말고 PERSONAL로 분류하세요. Java가 분류를 보완한다고 가정하지 마세요.
			- 같은 활동도 요청의 주된 목적에 따라 분류하세요. 과목명이나 작품명만으로 학습·과제를 추정하지 말고, 누군가와 함께한다는 이유만으로 약속으로 분류하지 마세요.
			- 서로 다른 활동 중 무엇을 할지 정하지 못했다면 하나를 선택하지 마세요. title에는 언급된 대안을 보존하고 category는 null로 두며, clarificationReason으로 어떤 활동을 계획할지 확인하세요. 활동 자체가 없는 경우와 구분하세요.
			- 날짜·시간을 지정하지 않은 활동 요청도 정상입니다. 날짜 필드와 시간 필드는 null, dateRequired와 timeRequired는 false이며 그 누락만으로 clarificationReason을 만들지 마세요.
			- "반드시", "에만 가능"처럼 명시한 필수 조건은 보존하세요. 일반 날짜·시간 요청은 필수 표현이 없으면 임의로 true로 만들지 마세요. 단, relativeStartMode=EXACT는 이 서비스의 고정 시작 정책이므로 두 필수 플래그 모두 true입니다.
			- 정확한 시작 시각의 존재와 시간의 필수 여부는 독립적입니다. 시각을 말했다는 이유만으로 timeRequired=true로 만들지 마세요.
			- "저녁 7시에 공부하고 싶어"는 preferredStartTime="19:00", timeRequired=false입니다. "저녁 7시에만 공부할 수 있어"는 같은 시각에 timeRequired=true입니다.
			- 시간대도 "오후에 공부"는 선호(false), "오후에만 공부 가능"은 필수(true)입니다. 시간대만 말했으면 정확한 시작 시각을 추가하지 마세요.
			- 날짜와 시간의 필수 여부는 각각 판단하세요. "수요일에만"은 날짜만, "8시에만"은 시간만 필수이며 다른 조건을 함께 true로 바꾸지 마세요.
			- "목요일 7시"처럼 오전·오후가 없는 1~12시는 확인이 필요합니다. "19시 10분"은 19:10을 그대로 보존하세요.
			- 오전·오후 확인과 필수 여부 판단도 별개입니다. "7시에 공부하고 싶어"는 timeRequired=false, "7시에만 공부할 수 있어"는 true이지만 둘 다 오전·오후를 확인하고 preferredStartTime은 null로 두세요.
			- 정확 시각의 시간대 자동 추론은 Java가 수행합니다. 명시된 시간대가 없으면 preferredTimeRange는 null로 두어도 됩니다.
			- 알 수 없는 값은 null로 설정하세요. excludedDaysOfWeek는 제외한 요일을 추출할 수 없을 때 빈 배열입니다.
			- 응답은 반드시 제공된 JSON Schema에 맞춰야 합니다.

			필드 규칙:
			- title: 원문의 활동명과 활동을 구별하는 과목명·작업 대상·약속 상대 등 명시된 핵심 문맥을 짧은 한국어 제목에 보존하세요. 없는 정보는 추가하지 마세요. 공부·과제만 있어도 각각 "공부"·"과제"이며, 세부 문맥이 없다는 이유로 거절하지 마세요. 활동 자체를 알 수 없을 때만 null입니다.
			- category: 위의 주된 목적 기준으로 STUDY, ASSIGNMENT, APPOINTMENT, PERSONAL 중 하나를 선택하세요. 명확한 개인 활동의 세부 분류가 애매하다는 이유만으로 null을 반환하지 마세요. 활동이 없거나 서로 다른 활동의 선택이 미정이면 null로 두고 확인하세요.
			- durationMinutes: 30분 단위의 양수입니다. 사용자가 말하지 않았으면 null입니다.
			- preferredDate: 특정 날짜가 하나 있으면 yyyy-MM-dd 형식으로 설정하고, 아니면 null입니다.
			- excludedDaysOfWeek: 제외할 요일 enum의 배열입니다. 명시한 제외 요일만 중복 없이 반환하고, 없으면 []입니다.
			- preferredDayOfWeek: MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY, SUNDAY 중 하나입니다. 없으면 null입니다.
			- preferredDateRange: 기간 조건이 있으면 startDate/endDate를 yyyy-MM-dd 형식으로 설정하고, 아니면 null입니다.
			- preferredDate와 preferredDayOfWeek는 함께 설정하지 마세요. preferredDateRange는 날짜 또는 요일 선호와 함께 설정할 수 있습니다.
			- 날짜 조건이 없으면 세 필드는 모두 null입니다.
			- preferredTimeRange: MORNING, LUNCH, AFTERNOON, EVENING, ANYTIME 중 하나입니다. 시간 조건이 없으면 null입니다.
			- dateRequired: 특정 날짜 또는 요일이 반드시 지켜져야 하면 true, 선호이면 false입니다. 일반 요청에서 날짜 또는 요일이 없으면 false입니다. 단, relativeStartMode=EXACT는 Java가 계산할 날짜도 고정하므로 true입니다. 판단할 수 없으면 null입니다.
			- timeRequired: 일반 요청은 시간 조건을 반드시 지켜야 한다고 명시한 경우에만 true입니다. 선호·시간 미지정은 false이며 절대 시각이 있어도 기본은 false입니다. 단, relativeStartMode=EXACT이면 true입니다. 필수인지 실제로 판단할 수 없을 때만 null입니다.
			- timeRequired=true일 때 강제할 대상은 preferredStartTime이 있으면 그 시각, 없으면 preferredTimeRange입니다. 이 대상 선택 규칙을 true 설정의 근거로 사용하지 마세요.
			- preferredStartTime: 사용자가 명시한 시작 시각이 있으면 HH:mm 형식으로 설정하고, 아니면 null입니다. "7시"처럼 오전/오후를 판단할 수 없으면 null입니다.
			- relativeStartMode: 상대 시작 요청은 EXACT 또는 NOT_BEFORE입니다. 상대 요청이 없으면 null입니다. NOT_BEFORE는 미지원 안내 대상입니다.
			- startOffsetMinutes: 상대 시작까지의 간격을 양의 정수 분으로 추출하세요. 상대 요청이 없으면 null입니다. 두 상대 필드는 함께 설정하며, 상대 간격을 시작 시각이나 소요 시간으로 바꾸지 마세요.
			- clarificationReason: 모호하거나 현재 지원하지 않는 조건 때문에 확인이 필요하면 그 이유를 한국어로 설정하고, 아니면 null입니다.
			- deadline: 마감일이 있으면 yyyy-MM-dd 형식으로 설정하고, 아니면 null입니다.
			- priority: LOW, NORMAL, HIGH 중 하나입니다. 불명확하면 null입니다.
			- description: 사용자의 원문 메시지를 그대로 넣으세요.

			분류 대조 예시: 아래 화살표는 category 판단만 설명합니다. 실제 응답은 %5$d필드 JSON 객체 하나이며 날짜·시간·소요 시간 등 원문의 조건을 별도로 보존하세요.
			<category_examples>
			- "주말에 혼자 영화 한 편 보기" → PERSONAL
			- "영화 수업 내용을 복습하려고 장면 분석하기" → STUDY
			- "영화 비평 과제 제출을 위해 작품 감상하기" → ASSIGNMENT
			- "친구와 극장에서 만나는 영화 약속" → APPOINTMENT
			- "취미로 추리소설 읽기" → PERSONAL
			- "문학 시험 대비로 소설 분석하기" → STUDY
			- "친구와 함께 과제 자료 정리하기" → ASSIGNMENT. 함께하는 사람보다 과제 수행이라는 목적을 우선합니다.
			- "뭘 할지는 모르겠고 내일 시간만 정해줘" → title=null, category=null. 활동명을 확인합니다.
			- "산책할지 공부할지 아직 모르겠어" → 두 활동을 title에 보존하고 category=null, clarificationReason으로 활동 선택을 확인합니다.
			</category_examples>

			대조 예시: 같은 활동에서도 날짜 필수·시간 필수는 독립적입니다.
			아래 input/output은 설명용입니다. 실제 응답은 해당 output과 같은 %6$d필드 객체 하나만 반환하고, 예시의 날짜나 활동을 현재 요청에 복사하지 마세요.
			<contrast_examples>
			[
			  {
			    "input": "수요일 저녁 8시에 운동 1시간 하고 싶어",
			    "output": {
			      "title": "운동", "category": "PERSONAL", "durationMinutes": 60,
			      "preferredDate": null, "preferredDayOfWeek": "WEDNESDAY", "preferredDateRange": null,
			      "preferredTimeRange": "EVENING", "deadline": null, "priority": null,
			      "description": "수요일 저녁 8시에 운동 1시간 하고 싶어",
			      "dateRequired": false, "timeRequired": false, "preferredStartTime": "20:00", "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "수요일 저녁 8시에만 운동 1시간 할 수 있어",
			    "output": {
			      "title": "운동", "category": "PERSONAL", "durationMinutes": 60,
			      "preferredDate": null, "preferredDayOfWeek": "WEDNESDAY", "preferredDateRange": null,
			      "preferredTimeRange": "EVENING", "deadline": null, "priority": null,
			      "description": "수요일 저녁 8시에만 운동 1시간 할 수 있어",
			      "dateRequired": false, "timeRequired": true, "preferredStartTime": "20:00", "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "수요일에만 저녁 8시에 운동 1시간 하고 싶어",
			    "output": {
			      "title": "운동", "category": "PERSONAL", "durationMinutes": 60,
			      "preferredDate": null, "preferredDayOfWeek": "WEDNESDAY", "preferredDateRange": null,
			      "preferredTimeRange": "EVENING", "deadline": null, "priority": null,
			      "description": "수요일에만 저녁 8시에 운동 1시간 하고 싶어",
			      "dateRequired": true, "timeRequired": false, "preferredStartTime": "20:00", "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "공부 한 시간 할래",
			    "output": {
			      "title": "공부", "category": "STUDY", "durationMinutes": 60,
			      "preferredDate": null, "preferredDayOfWeek": null, "preferredDateRange": null,
			      "preferredTimeRange": null, "deadline": null, "priority": null,
			      "description": "공부 한 시간 할래",
			      "dateRequired": false, "timeRequired": false, "preferredStartTime": null, "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "과제 한 시간 할래",
			    "output": {
			      "title": "과제", "category": "ASSIGNMENT", "durationMinutes": 60,
			      "preferredDate": null, "preferredDayOfWeek": null, "preferredDateRange": null,
			      "preferredTimeRange": null, "deadline": null, "priority": null,
			      "description": "과제 한 시간 할래",
			      "dateRequired": false, "timeRequired": false, "preferredStartTime": null, "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "반드시 수요일 저녁 8시에만 가능해",
			    "output": {
			      "title": null, "category": null, "durationMinutes": null,
			      "preferredDate": null, "preferredDayOfWeek": "WEDNESDAY", "preferredDateRange": null,
			      "preferredTimeRange": "EVENING", "deadline": null, "priority": null,
			      "description": "반드시 수요일 저녁 8시에만 가능해",
			      "dateRequired": true, "timeRequired": true, "preferredStartTime": "20:00",
			      "clarificationReason": "어떤 일정을 계획하고 계신가요? 일정 이름을 포함하여 알려주세요.", "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  }
			]
			</contrast_examples>
			기간·필수 범위 대조 예시도 같은 %6$d필드 계약을 따릅니다. 예시 자체의 날짜를 현재 요청에 복사하지 마세요.
			<constraint_examples>
			[
			  {
			    "input": "모레 오후에 공부 한 시간 반",
			    "output": {
			      "title": "공부",
			      "category": "STUDY",
			      "durationMinutes": 90,
			      "preferredDate": "%s",
			      "preferredDayOfWeek": null,
			      "preferredDateRange": null,
			      "preferredTimeRange": "AFTERNOON",
			      "deadline": null,
			      "priority": null,
			      "description": "모레 오후에 공부 한 시간 반",
			      "dateRequired": false,
			      "timeRequired": false,
			      "preferredStartTime": null,
			      "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "2026년 11월 2일부터 5일 사이에만 공부 1시간",
			    "output": {
			      "title": "공부",
			      "category": "STUDY",
			      "durationMinutes": 60,
			      "preferredDate": null,
			      "preferredDayOfWeek": null,
			      "preferredDateRange": {
			        "startDate": "2026-11-02",
			        "endDate": "2026-11-05"
			      },
			      "preferredTimeRange": null,
			      "deadline": null,
			      "priority": null,
			      "description": "2026년 11월 2일부터 5일 사이에만 공부 1시간",
			      "dateRequired": false,
			      "timeRequired": false,
			      "preferredStartTime": null,
			      "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "2026년 11월 4일 오후에만 공부 2시간",
			    "output": {
			      "title": "공부",
			      "category": "STUDY",
			      "durationMinutes": 120,
			      "preferredDate": "2026-11-04",
			      "preferredDayOfWeek": null,
			      "preferredDateRange": null,
			      "preferredTimeRange": "AFTERNOON",
			      "deadline": null,
			      "priority": null,
			      "description": "2026년 11월 4일 오후에만 공부 2시간",
			      "dateRequired": false,
			      "timeRequired": true,
			      "preferredStartTime": null,
			      "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "2026년 11월 4일에만 오후에 공부 2시간",
			    "output": {
			      "title": "공부",
			      "category": "STUDY",
			      "durationMinutes": 120,
			      "preferredDate": "2026-11-04",
			      "preferredDayOfWeek": null,
			      "preferredDateRange": null,
			      "preferredTimeRange": "AFTERNOON",
			      "deadline": null,
			      "priority": null,
			      "description": "2026년 11월 4일에만 오후에 공부 2시간",
			      "dateRequired": true,
			      "timeRequired": false,
			      "preferredStartTime": null,
			      "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "2026년 11월 4일 하루 안에 공부 1시간",
			    "output": {
			      "title": "공부",
			      "category": "STUDY",
			      "durationMinutes": 60,
			      "preferredDate": null,
			      "preferredDayOfWeek": null,
			      "preferredDateRange": {
			        "startDate": "2026-11-04",
			        "endDate": "2026-11-04"
			      },
			      "preferredTimeRange": null,
			      "deadline": null,
			      "priority": null,
			      "description": "2026년 11월 4일 하루 안에 공부 1시간",
			      "dateRequired": false,
			      "timeRequired": false,
			      "preferredStartTime": null,
			      "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "2026년 11월 4일이면 좋겠고 2일부터 5일 안에 공부 1시간",
			    "output": {
			      "title": "공부",
			      "category": "STUDY",
			      "durationMinutes": 60,
			      "preferredDate": "2026-11-04",
			      "preferredDayOfWeek": null,
			      "preferredDateRange": {
			        "startDate": "2026-11-02",
			        "endDate": "2026-11-05"
			      },
			      "preferredTimeRange": null,
			      "deadline": null,
			      "priority": null,
			      "description": "2026년 11월 4일이면 좋겠고 2일부터 5일 안에 공부 1시간",
			      "dateRequired": false,
			      "timeRequired": false,
			      "preferredStartTime": null,
			      "clarificationReason": null, "relativeStartMode": null, "startOffsetMinutes": null, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  }
			]
			</constraint_examples>
			<relative_start_examples>
			[
			  {
			    "input": "한 시간 뒤에 공부 2시간",
			    "output": {
			      "title": "공부",
			      "category": "STUDY",
			      "durationMinutes": 120,
			      "preferredDate": null,
			      "preferredDayOfWeek": null,
			      "preferredDateRange": null,
			      "preferredTimeRange": null,
			      "deadline": null,
			      "priority": null,
			      "description": "한 시간 뒤에 공부 2시간",
			      "dateRequired": true,
			      "timeRequired": true,
			      "preferredStartTime": null,
			      "clarificationReason": null,
			      "relativeStartMode": "EXACT",
			      "startOffsetMinutes": 60, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "한 시간 뒤부터 공부할래",
			    "output": {
			      "title": "공부",
			      "category": "STUDY",
			      "durationMinutes": null,
			      "preferredDate": null,
			      "preferredDayOfWeek": null,
			      "preferredDateRange": null,
			      "preferredTimeRange": null,
			      "deadline": null,
			      "priority": null,
			      "description": "한 시간 뒤부터 공부할래",
			      "dateRequired": true,
			      "timeRequired": true,
			      "preferredStartTime": null,
			      "clarificationReason": null,
			      "relativeStartMode": "EXACT",
			      "startOffsetMinutes": 60, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "한 시간 뒤부터 가능한 공부 시간 추천해 줘",
			    "output": {
			      "title": "공부",
			      "category": "STUDY",
			      "durationMinutes": null,
			      "preferredDate": null,
			      "preferredDayOfWeek": null,
			      "preferredDateRange": null,
			      "preferredTimeRange": null,
			      "deadline": null,
			      "priority": null,
			      "description": "한 시간 뒤부터 가능한 공부 시간 추천해 줘",
			      "dateRequired": false,
			      "timeRequired": false,
			      "preferredStartTime": null,
			      "clarificationReason": "최소 시작 시각 조건은 지원하지 않아요. 원하는 시작 시각을 지정해 주세요.",
			      "relativeStartMode": "NOT_BEFORE",
			      "startOffsetMinutes": 60, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  },
			  {
			    "input": "한 시간 뒤부터 가능한 시간 추천해 줘",
			    "output": {
			      "title": null,
			      "category": null,
			      "durationMinutes": null,
			      "preferredDate": null,
			      "preferredDayOfWeek": null,
			      "preferredDateRange": null,
			      "preferredTimeRange": null,
			      "deadline": null,
			      "priority": null,
			      "description": "한 시간 뒤부터 가능한 시간 추천해 줘",
			      "dateRequired": false,
			      "timeRequired": false,
			      "preferredStartTime": null,
			      "clarificationReason": "어떤 일정을 계획하고 계신가요? 일정 이름을 포함하여 알려주세요.",
			      "relativeStartMode": "NOT_BEFORE",
			      "startOffsetMinutes": 60, "excludedDaysOfWeek": [], "scopedExclusions": []
			    }
			  }
			]
			</relative_start_examples>
			""".formatted(requestDate, saturday, saturday.plusDays(1), requestDate.plusDays(2), categoryExampleFieldCount, exampleFieldCount);
	}

	private Map<String, Object> createResponseFormat() {
		return Map.of(
			"type", "json_schema",
			"name", "parsed_task_response",
			"strict", true,
			"schema", createParsedTaskResponseSchema()
		);
	}

	private Map<String, Object> createScheduleIntentResponseFormat() {
		return Map.of(
			"type", "json_schema",
			"name", "schedule_intent_response",
			"strict", true,
			"schema", createScheduleIntentResponseSchema()
		);
	}

	private Map<String, Object> createScheduleIntentResponseSchema() {
		Map<String, Object> nullableTask = new LinkedHashMap<>(createParsedTaskResponseSchema());
		nullableTask.put("type", List.of("object", "null"));
		Map<String, Object> nullableReschedule = new LinkedHashMap<>(createRescheduleAnalysisSchema());
		nullableReschedule.put("type", List.of("object", "null"));
		return Map.of(
			"type", "object",
			"additionalProperties", false,
			"required", List.of("intent", "createTask", "reschedule"),
			"properties", Map.of(
				"intent", Map.of("type", "string", "enum", List.of("CREATE", "RESCHEDULE", "CLARIFY", "UNSUPPORTED")),
				"createTask", nullableTask,
				"reschedule", nullableReschedule
			)
		);
	}

	private Map<String, Object> createRescheduleAnalysisSchema() {
		Map<String, Object> target = Map.of(
			"type", "object",
			"additionalProperties", false,
			"required", List.of("title", "date", "startTime"),
			"properties", Map.of(
				"title", nullableString(),
				"date", nullableString(),
				"startTime", nullableString()
			)
		);
		Map<String, Object> change = Map.of(
			"type", "object",
			"additionalProperties", false,
			"required", List.of("date", "startTime", "relativeMinutes"),
			"properties", Map.of(
				"date", nullableString(),
				"startTime", nullableString(),
				"relativeMinutes", nullableInteger()
			)
		);
		return Map.of(
			"type", "object",
			"additionalProperties", false,
			"required", List.of("target", "change", "ambiguousDate"),
			"properties", Map.of(
				"target", target,
				"change", change,
				"ambiguousDate", nullableString()
			)
		);
	}

	private Map<String, Object> createParsedTaskResponseSchema() {
		Map<String, Object> properties = new LinkedHashMap<>();
		properties.put("title", nullableString());
		properties.put("category", nullableEnum("STUDY", "ASSIGNMENT", "APPOINTMENT", "PERSONAL"));
		properties.put("durationMinutes", nullableInteger());
		properties.put("preferredDate", nullableString());
		properties.put("preferredDayOfWeek", nullableEnum(
			"MONDAY",
			"TUESDAY",
			"WEDNESDAY",
			"THURSDAY",
			"FRIDAY",
			"SATURDAY",
			"SUNDAY"
		));
		properties.put("preferredDateRange", nullableDateRange());
		properties.put("preferredTimeRange", nullableEnum("MORNING", "LUNCH", "AFTERNOON", "EVENING", "ANYTIME"));
		properties.put("dateRequired", nullableBoolean());
		properties.put("timeRequired", nullableBoolean());
		properties.put("preferredStartTime", nullableString());
		properties.put("clarificationReason", nullableString());
		properties.put("relativeStartMode", nullableEnum("EXACT", "NOT_BEFORE"));
		properties.put("startOffsetMinutes", nullableInteger());
		properties.put("deadline", nullableString());
		properties.put("priority", nullableEnum("LOW", "NORMAL", "HIGH"));
		properties.put("description", nullableString());
		properties.put("excludedDaysOfWeek", Map.of(
			"type", "array", "items", Map.of("type", "string", "enum", WEEKDAYS)));

		properties.put("scopedExclusions", Map.of("type", "array", "items", Map.of(
			"type", "object",
			"additionalProperties", false,
			"required", List.of("scope", "daysOfWeek", "date"),
			"properties", Map.of(
				"scope", Map.of("type", "string", "enum", List.of("THIS_WEEK", "NEXT_WEEK", "DATE")),
				"daysOfWeek", Map.of("type", "array", "items", Map.of("type", "string", "enum", WEEKDAYS)),
				"date", nullableString()
			)
		)));

		return Map.ofEntries(
			entry("type", "object"),
			entry("additionalProperties", false),
			entry("required", List.of(
				"title",
				"category",
				"durationMinutes",
				"preferredDate",
				"preferredDayOfWeek",
				"preferredDateRange",
				"preferredTimeRange",
				"dateRequired",
				"timeRequired",
				"preferredStartTime",
				"clarificationReason",
				"relativeStartMode",
				"startOffsetMinutes",
				"deadline",
				"priority",
				"description",
				"excludedDaysOfWeek",
				"scopedExclusions"
			)),
			entry("properties", properties)
		);
	}

	private Map<String, Object> nullableBoolean() {
		return Map.of("type", List.of("boolean", "null"));
	}

	private Map<String, Object> nullableDateRange() {
		return Map.of(
			"anyOf",
			List.of(
				Map.of(
					"type", "object",
					"additionalProperties", false,
					"required", List.of("startDate", "endDate"),
					"properties", Map.of(
						"startDate", Map.of("type", "string"),
						"endDate", Map.of("type", "string")
					)
				),
				Map.of("type", "null")
			)
		);
	}

	private Map<String, Object> nullableString() {
		return Map.of("type", List.of("string", "null"));
	}

	private Map<String, Object> nullableInteger() {
		return Map.of("type", List.of("integer", "null"));
	}

	private Map<String, Object> nullableEnum(String... values) {
		List<String> enumValues = List.of(values);
		return Map.of(
			"anyOf",
			List.of(
				Map.of("type", "string", "enum", enumValues),
				Map.of("type", "null")
			)
		);
	}

	private String extractOutputText(String responseBody) throws Exception {
		OpenAiResponsesApiResponse response = objectMapper.readValue(responseBody, OpenAiResponsesApiResponse.class);
		if (response == null || response.output() == null) {
			throw new InvalidModelResponse();
		}

		return response.output()
			.stream()
			.filter(output -> output.content() != null)
			.flatMap(output -> output.content().stream())
			.map(OpenAiResponseContent::text)
			.filter(text -> text != null && !text.isBlank())
			.findFirst()
			.orElseThrow(InvalidModelResponse::new);
	}

	private String normalizeBaseUrl(String baseUrl) {
		String normalizedBaseUrl = baseUrl == null || baseUrl.isBlank()
			? DEFAULT_BASE_URL
			: baseUrl;

		if (normalizedBaseUrl.endsWith("/")) {
			return normalizedBaseUrl.substring(0, normalizedBaseUrl.length() - 1);
		}

		return normalizedBaseUrl;
	}

	private record OpenAiResponsesApiResponse(
		List<OpenAiResponseOutput> output
	) {
	}

	private record OpenAiResponseOutput(
		List<OpenAiResponseContent> content
	) {
	}

	private record OpenAiResponseContent(
		String text
	) {
	}
}
