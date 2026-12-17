package me.timetablescheduler.domain.llm.service;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.timetablescheduler.domain.llm.dto.DateRange;
import me.timetablescheduler.domain.llm.dto.LlmParseRequest;
import me.timetablescheduler.domain.llm.dto.ParsedTaskResponse;
import me.timetablescheduler.domain.llm.dto.ScheduleIntent;
import me.timetablescheduler.domain.llm.dto.ScheduleIntentResponse;
import me.timetablescheduler.domain.llm.external.OpenAiClient;
import me.timetablescheduler.domain.recommendation.type.PreferredTimeRange;
import me.timetablescheduler.domain.task.type.DateExclusions;
import me.timetablescheduler.domain.task.type.TaskPriority;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.LlmException;
import me.timetablescheduler.global.exception.LlmException.ReasonCode;
import org.springframework.stereotype.Service;

// LLM 호출
// 응답 검증
// 기본값 보정
// Task 생성에 쓸 수 있는 형태로 정리
@Service
@RequiredArgsConstructor
@Slf4j
public class LlmParsingService {
	// 프롬프트·응답 계약 또는 Java 해석 정책을 변경할 때 함께 올린다.
	private static final int ANALYSIS_VERSION = 5;
	private enum AnalysisStage { INPUT, OPENAI_CALL, MODEL_RESPONSE, SOURCE_VALIDATION, NORMALIZATION, FINAL_VALIDATION }

	private static final int TIME_SLOT_MINUTES = 30;
	private static final int DEFAULT_DURATION_MINUTES = 60; // 소요 시간 없을 때 기본값
	private static final int TASK_TITLE_MAX_LENGTH = 100;
	private static final int TASK_DESCRIPTION_MAX_LENGTH = 500;
	private final OpenAiClient openAiClient;
	private final Clock clock;
	private final LlmTemporalNormalizer temporalNormalizer = new LlmTemporalNormalizer();
	private final LlmDateExclusionValidator exclusionValidator = new LlmDateExclusionValidator();

	public ParsedTaskResponse parseTask(LlmParseRequest request) {
		long started = System.nanoTime();
		AnalysisTrace trace = new AnalysisTrace(AnalysisStage.INPUT);
		try {
			if (request == null || request.message() == null || request.message().isBlank()) {
				throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_REQUEST);
			}
			if (request.durationOverrideMinutes() != null) {
				validateDuration(request.durationOverrideMinutes());
			}
			LocalDateTime requestedAt = LocalDateTime.ofInstant(clock.instant(), ZoneId.of("Asia/Seoul"));
			trace.stage = AnalysisStage.OPENAI_CALL;
			ParsedTaskResponse parsed = openAiClient.parseTask(request.message(), requestedAt.toLocalDate());
			trace.stage = AnalysisStage.MODEL_RESPONSE;
			if (parsed == null) {
				throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
			}

			return validateAndNormalize(request, parsed, requestedAt, trace);
		} catch (RuntimeException failure) {
			String code = "UNEXPECTED";
			String reason = "NONE";
			if (failure instanceof LlmException llm) {
				code = llm.getExceptionCode().name();
				if (llm.getReasonCode() != null) reason = llm.getReasonCode().name();
				if (llm instanceof OpenAiClient.InvalidModelResponse) {
					trace.stage = AnalysisStage.MODEL_RESPONSE;
				}
			}
			log.warn("llm_analysis_failed stage={} errorCode={} reasonCode={} analysisVersion={} elapsedMs={}",
				trace.stage, code, reason, ANALYSIS_VERSION, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
			throw failure;
		}
	}

	/** 새 일정·기존 일정 변경 요청을 한 번의 모델 호출로 구분한다. */
	public ScheduleIntentResponse parseScheduleIntent(LlmParseRequest request, ScheduleIntent requestedOperation) {
		long started = System.nanoTime();
		AnalysisTrace trace = new AnalysisTrace(AnalysisStage.INPUT);
		try {
			if (request == null || request.message() == null || request.message().isBlank()) {
				throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_REQUEST);
			}
			if (request.durationOverrideMinutes() != null) {
				validateDuration(request.durationOverrideMinutes());
			}
			if (requestedOperation != null && requestedOperation != ScheduleIntent.CREATE) {
				throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_REQUEST);
			}

			LocalDateTime requestedAt = LocalDateTime.ofInstant(clock.instant(), ZoneId.of("Asia/Seoul"));
			trace.stage = AnalysisStage.OPENAI_CALL;
			ScheduleIntentResponse response = openAiClient.parseScheduleIntent(
				request.message(), requestedAt.toLocalDate(), requestedOperation);
			trace.stage = AnalysisStage.MODEL_RESPONSE;
			validateScheduleIntent(response);
			if (response.intent() != ScheduleIntent.CREATE) {
				return response;
			}
			return new ScheduleIntentResponse(ScheduleIntent.CREATE,
				validateAndNormalize(request, response.createTask(), requestedAt, trace));
		} catch (RuntimeException failure) {
			logAnalysisFailure(trace, started, failure);
			throw failure;
		}
	}

	private void validateScheduleIntent(ScheduleIntentResponse response) {
		if (response == null || response.intent() == null) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}
		if (response.intent() == ScheduleIntent.CREATE && response.createTask() == null) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}
		if (response.intent() != ScheduleIntent.CREATE && response.createTask() != null) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}
		var reschedule = response.reschedule();
		if (response.intent() == ScheduleIntent.RESCHEDULE) {
			if (reschedule == null || reschedule.target() == null || reschedule.change() == null) {
				throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
			}
		} else if (reschedule != null) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}
	}

	private ParsedTaskResponse validateAndNormalize(
		LlmParseRequest request,
		ParsedTaskResponse parsed,
		LocalDateTime requestedAt,
		AnalysisTrace trace
	) {
		trace.stage = AnalysisStage.SOURCE_VALIDATION;
		validateTitle(parsed);
		temporalNormalizer.validateSupportedRequest(request.message());
		var exclusions = exclusionValidator.verify(request.message(), parsed, requestedAt.toLocalDate());
		String schedulingSource = exclusions.schedulingSource();
		parsed = parsed.withExcludedDates(exclusions.dates());
		validateSourceIntent(schedulingSource, parsed);
		validateClarification(parsed, exclusions, requestedAt);
		validateDateCondition(parsed);
		validateDateRange(parsed.preferredDateRange());

		trace.stage = AnalysisStage.NORMALIZATION;
		ParsedTaskResponse temporal = temporalNormalizer.normalize(parsed, exclusions, requestedAt);
		ParsedTaskResponse normalized = normalize(temporal, request).withExcludedDates(exclusions.dates());
		trace.stage = AnalysisStage.FINAL_VALIDATION;
		validate(normalized);
		validateSourceIntent(schedulingSource, normalized);
		return normalized;
	}

	private void logAnalysisFailure(AnalysisTrace trace, long started, RuntimeException failure) {
		String code = "UNEXPECTED";
		String reason = "NONE";
		if (failure instanceof LlmException llm) {
			code = llm.getExceptionCode().name();
			if (llm.getReasonCode() != null) reason = llm.getReasonCode().name();
			if (llm instanceof OpenAiClient.InvalidModelResponse) {
				trace.stage = AnalysisStage.MODEL_RESPONSE;
			}
		}
		log.warn("llm_analysis_failed stage={} errorCode={} reasonCode={} analysisVersion={} elapsedMs={}",
			trace.stage, code, reason, ANALYSIS_VERSION, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
	}

	private static final class AnalysisTrace {
		private AnalysisStage stage;

		private AnalysisTrace(AnalysisStage stage) {
			this.stage = stage;
		}
	}

	// 검증
	private void validate(ParsedTaskResponse response) {
		validateRequiredFields(response);
		validateDuration(response.durationMinutes());
		validateDateCondition(response);
		validateDateRange(response.preferredDateRange());
		validateIntentCondition(response);
		DateRange range = response.preferredDateRange();
		if (DateExclusions.conflicts(response.excludedDaysOfWeek(), response.excludedDates(), response.preferredDate(), response.preferredDayOfWeek(),
			range == null ? null : range.startDate(), range == null ? null : range.endDate(), response.deadline(), response.dateRequired())) {
			throw clarification(hasRequiredDateConflict(response));
		}
	}

	private void validateClarification(ParsedTaskResponse response, LlmDateExclusionValidator.Verified exclusions, LocalDateTime requestedAt) {
		if (response.clarificationReason() == null || response.clarificationReason().isBlank()) {
			return;
		}
		boolean confirmedConflict = false;
		if (hasRequiredDateConflict(response)) {
			try {
				validateDateRange(response.preferredDateRange());
				confirmedConflict = hasRequiredDateConflict(temporalNormalizer.normalize(response, exclusions, requestedAt));
			} catch (LlmException ignored) {
				// 원문과 추출 결과가 어긋나면 기존 확인 오류를 유지하고 구체적인 사유를 붙이지 않는다.
			}
		}
		throw clarification(confirmedConflict);
	}

	private boolean hasRequiredDateConflict(ParsedTaskResponse response) {
		var excluded = response.excludedDaysOfWeek();
		return Boolean.TRUE.equals(response.dateRequired())
			&& excluded.size() < java.time.DayOfWeek.values().length
			&& (response.preferredDate() == null || response.preferredDayOfWeek() == null)
			&& DateExclusions.conflictsWithRequiredDate(excluded, response.excludedDates(), response.preferredDate(),
				response.preferredDayOfWeek(), response.dateRequired());
	}

	private LlmException clarification(boolean requiredDateConflict) {
		return requiredDateConflict ? new LlmException(ReasonCode.REQUIRED_DATE_EXCLUDED)
			: new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
	}

	private void validateRequiredFields(ParsedTaskResponse response) {
		validateTitle(response);

		if (response.title().length() > TASK_TITLE_MAX_LENGTH
			|| response.description() == null
			|| response.description().length() > TASK_DESCRIPTION_MAX_LENGTH) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}

		if (response.category() == null) {
			throw new LlmException(ExceptionCode.MISSING_LLM_CATEGORY);
		}
	}

	private void validateTitle(ParsedTaskResponse response) {
		if (response.title() == null || response.title().isBlank()) {
			throw new LlmException(ExceptionCode.MISSING_LLM_TITLE);
		}
	}

	private void validateDateCondition(ParsedTaskResponse response) {
		if (response.preferredDate() != null && response.preferredDayOfWeek() != null) {
			throw new LlmException(ExceptionCode.INVALID_LLM_DATE_CONDITION);
		}
	}

	private void validateIntentCondition(ParsedTaskResponse response) {
		if (response.dateRequired() == null || response.timeRequired() == null) {
			throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
		}

		boolean hasDateOrDay = response.preferredDate() != null || response.preferredDayOfWeek() != null;
		if (Boolean.TRUE.equals(response.dateRequired()) && !hasDateOrDay) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}

		LocalTime preferredStartTime = response.preferredStartTime();
		if (preferredStartTime != null && (preferredStartTime.getSecond() != 0 || preferredStartTime.getNano() != 0)) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}

		boolean hasUsableTimeRange = response.preferredTimeRange() != null
			&& response.preferredTimeRange() != PreferredTimeRange.ANYTIME;
		if (Boolean.TRUE.equals(response.timeRequired()) && preferredStartTime == null && !hasUsableTimeRange) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}

		if (preferredStartTime != null && hasUsableTimeRange
			&& (preferredStartTime.isBefore(response.preferredTimeRange().getStartTime())
				|| !preferredStartTime.isBefore(response.preferredTimeRange().getEndTime()))) {
			throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
		}
	}

	private void validateDuration(Integer durationMinutes) {
		if (durationMinutes <= 0) {
			throw new LlmException(ExceptionCode.INVALID_LLM_DURATION);
		}

		if (durationMinutes % TIME_SLOT_MINUTES != 0) {
			throw new LlmException(ExceptionCode.INVALID_LLM_DURATION);
		}
	}

	private void validateDateRange(DateRange dateRange) {
		if (dateRange == null) { // 항상 필요한 필드 아님
			return;
		}

		if (dateRange.startDate() == null || dateRange.endDate() == null) {
			throw new LlmException(ExceptionCode.INVALID_LLM_DATE_RANGE);
		}

		if (dateRange.startDate().isAfter(dateRange.endDate())) {
			throw new LlmException(ExceptionCode.INVALID_LLM_DATE_RANGE);
		}
	}

	/** 원문을 다시 구조화하지 않고, 명백한 미지원 조건과 명시 시각의 유실·모순만 거절한다. */
	private void validateSourceIntent(String source, ParsedTaskResponse parsed) {
		// 숫자 의미를 다시 해석하지 않고 상대 조건의 추출 누락·가짜 필드만 검사한다.
		boolean hasRelativeSource = Pattern.compile("(?<![가-힣\\d])(?:\\d+|한|두|세|네|다섯|여섯|일곱|여덟|아홉|열|반)\\s*(?:시간(?:\\s*반)?|분)\\s*(?:뒤|후)(?=\\s|에|부터|만|$)")
			.matcher(source).find();
		boolean hasRelativeFields = parsed.relativeStartMode() != null || parsed.startOffsetMinutes() != null;
		// LLM이 추출한 간격의 한글 숫자는 Java에서 읽지 않는다. 단위·상대 표현만 확인한다.
		boolean hasRelativeUnit = Pattern.compile("(?:시간(?:\\s*반)?|분)\\s*(?:뒤|후)(?=\\s|에|부터|만|$)")
			.matcher(source).find();
		if ((hasRelativeSource && !hasRelativeFields) || (hasRelativeFields && !hasRelativeUnit)
			|| (hasRelativeFields && (parsed.relativeStartMode() == null || parsed.startOffsetMinutes() == null))) {
			throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
		}
		if (parsed.relativeStartMode() == me.timetablescheduler.domain.llm.dto.RelativeStartMode.NOT_BEFORE) {
			throw new LlmException(ExceptionCode.UNSUPPORTED_LLM_RELATIVE_START_RANGE);
		}
		// 명시적 요일 선택만 거절한다. 활동명의 /는 대상이 아니다.
		if (Pattern.compile("(?<![가-힣])[월화수목금토일](?:요일)?(?:\\s*/\\s*[월화수목금토일](?:요일)?)+\\s*중\\s*(?:하루|하나|한\\s*날)")
				.matcher(source).find()) {
			throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
		}
		if (Pattern.compile("(?:(?:요일|오전|오후|점심|저녁|밤)\\s*(?:또는|혹은)|(?:이번|다음)\\s*주\\s*(?:쯤|정도)|(?:되도록|가능하면)\\s*(?:이번|다음)\\s*주)")
			.matcher(source).find()) {
			throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
		}
		if (Pattern.compile("(?:요일|\\d{1,2}일)\\s*(?:에)?만").matcher(source).find()
			&& !Boolean.TRUE.equals(parsed.dateRequired())) {
			throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
		}
		if (Pattern.compile("(?:시(?:\\s*\\d{1,2}분)?|분|오전|오후|점심|저녁)\\s*(?:에)?만").matcher(source).find()
			&& !Boolean.TRUE.equals(parsed.timeRequired())) {
			throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
		}
		Matcher hours = Pattern.compile("(?<!\\d)(\\d{1,2}|열두|열한|열|아홉|여덟|일곱|여섯|다섯|네|세|두|한)\\s*시(?!간)(?:\\s*(\\d{1,2})\\s*분|\\s*(반))?").matcher(source);
		LocalTime sourceTime = null;
		while (hours.find()) {
			String suffix = source.substring(hours.end()).stripLeading();
			// 기존 시각 인식 범위를 재사용하여 붙여 쓴 시간대도 놓치지 않는다.
			if (Pattern.compile("^(?:\\d{1,2}|[영공일이삼사오육칠팔구십]+)\\s*초(?=\\s|에|부터|만|$)").matcher(suffix).find()) {
				throw new LlmException(ExceptionCode.UNSUPPORTED_LLM_START_SECONDS);
			}
			if (suffix.startsWith("까지") || suffix.startsWith("이후") || suffix.startsWith("이전")) {
				throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
			}
			String period = periodBefore(source, hours.start());
			int hour = hourNumber(hours.group(1));
			int minute = hours.group(2) != null ? Integer.parseInt(hours.group(2)) : hours.group(3) != null ? 30 : 0;
			if (hour >= 1 && hour <= 12 && period == null) {
				throw new LlmException(ReasonCode.AM_PM_REQUIRED);
			}
			hour = normalizePeriodHour(hour, period);
			sourceTime = verifySourceTime(parsed, sourceTime, hour, minute);
		}
		Matcher clockTimes = Pattern.compile("(?<!\\d)(\\d{1,2}):(\\d{2})(?!\\d)").matcher(source);
		while (clockTimes.find()) {
			String suffix = source.substring(clockTimes.end()).stripLeading();
			if (Pattern.compile("^:\\d{2}(?!\\d)").matcher(suffix).find()) {
				throw new LlmException(ExceptionCode.UNSUPPORTED_LLM_START_SECONDS);
			}
			if (suffix.startsWith("까지") || suffix.startsWith("이후") || suffix.startsWith("이전")) {
				throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
			}
			sourceTime = verifySourceTime(parsed, sourceTime,
				normalizePeriodHour(Integer.parseInt(clockTimes.group(1)), periodBefore(source, clockTimes.start())),
				Integer.parseInt(clockTimes.group(2)));
		}
	}

	private String periodBefore(String source, int offset) {
		String period = null;
		Matcher periods = Pattern.compile("오전|오후|아침|저녁|밤|새벽|점심").matcher(source.substring(0, offset));
		while (periods.find()) period = periods.group();
		return period;
	}

	private int normalizePeriodHour(int hour, String period) {
		if (hour < 1 || hour > 12 || period == null) return hour;
		// 밤 12시와 밤 1~5시는 자정 이후 시각으로 비교한다.
		if (period.equals("밤")) return hour == 12 ? 0 : hour <= 5 ? hour : hour + 12;
		boolean afternoon = period.equals("오후") || period.equals("저녁") || period.equals("점심");
		return hour % 12 + (afternoon ? 12 : 0);
	}

	private LocalTime verifySourceTime(ParsedTaskResponse parsed, LocalTime previous, int hour, int minute) {
		if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
			throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
		}
		LocalTime time = LocalTime.of(hour, minute);
		if ((previous != null && !previous.equals(time)) || !time.equals(parsed.preferredStartTime())) {
			throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
		}
		return time;
	}

	private int hourNumber(String value) {
		Map<String, Integer> korean = Map.ofEntries(Map.entry("한",1), Map.entry("두",2), Map.entry("세",3),
			Map.entry("네",4), Map.entry("다섯",5), Map.entry("여섯",6), Map.entry("일곱",7),
			Map.entry("여덟",8), Map.entry("아홉",9), Map.entry("열",10), Map.entry("열한",11), Map.entry("열두",12));
		return korean.containsKey(value) ? korean.get(value) : Integer.parseInt(value);
	}

	// 값 보정
	private ParsedTaskResponse normalize(ParsedTaskResponse parsed, LlmParseRequest request) {
		Integer chosenMinutes = request.durationOverrideMinutes() == null ? parsed.durationMinutes() : request.durationOverrideMinutes();
		int duration = chosenMinutes == null ? DEFAULT_DURATION_MINUTES : chosenMinutes;

		TaskPriority priority = parsed.priority() == null ? TaskPriority.NORMAL : parsed.priority();

		// 설명은 LLM의 요약·변경 결과가 아닌 실제 요청 원문을 저장한다.
		String description = request.message();

		return new ParsedTaskResponse(
			parsed.title(),
			parsed.category(),
			duration,
			parsed.preferredDate(),
			parsed.preferredDayOfWeek(),
			parsed.preferredDateRange(),
			parsed.preferredTimeRange(),
			parsed.deadline(),
			priority,
			description,
			parsed.dateRequired(),
			parsed.timeRequired(),
			parsed.preferredStartTime(),
			parsed.clarificationReason(),
			parsed.relativeStartMode(),
			parsed.startOffsetMinutes(),
			parsed.excludedDaysOfWeek()
		);
	}
}
