package me.timetablescheduler.domain.llm.service;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import me.timetablescheduler.domain.llm.dto.ParsedTaskResponse;
import me.timetablescheduler.domain.llm.dto.ScopedExclusion.Scope;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.LlmException;

/**
 * 모델이 추출한 제외 범위를 서울 요청일 기준으로 날짜로 변환한다.
 * 작품 제목을 제외 조건으로 잘못 추출한 경우(N11)는 구조적으로 유효하여 이 단계에서 구분할 수 없다.
 */
final class LlmDateExclusionValidator {
    private static final String DAY_GROUP = "(?:주말|평일|[월화수목금토일]요일)";
    private static final String DATE = "(?:\\d{4}\\s*년\\s*\\d{1,2}\\s*월\\s*\\d{1,2}\\s*일|\\d{4}-\\d{2}-\\d{2})";
    private static final String PARTIAL_DATE = "(?:오늘|내일|모레|어제|(?:\\d{1,2}\\s*월\\s*)?\\d{1,2}\\s*일|\\d{1,4}[-./]\\d{1,2}(?:[-./]\\d{1,2})?)";
    private static final String JOIN = "\\s*(?:과|와|및|[,·/])\\s*";
    private static final String EXCLUDE = "(?:에는|에만|은|는|을|를|에|만|도)?\\s*"
        + "(?:제외(?:하고|한|해\\s*(?:줘|주세요)|해|하면)?|빼고|빼\\s*(?:줘|주세요)|말고)(?=\\s|[,，.!?\"'”’]|$)";
    private static final Pattern EXCLUSION = Pattern.compile(
        "(?<![가-힣\\d])(?:(?<date>(?:" + DATE + "|" + PARTIAL_DATE + ")(?:" + JOIN + "(?:" + DATE + "|" + PARTIAL_DATE + "))*)"
            + "|(?<scope>(?<unsupportedScope>(?:이번|다다음|다음|지난|저번)\\s*달|시험\\s*기간|방학\\s*중|기간\\s*중)\\s*"
            + "|(?:이번|다다음|다음|지난|저번)\\s*(?:주\\s*)?|(?:" + DATE + "|" + PARTIAL_DATE + ")(?:과|와)?\\s*)?"
            + "(?<days>" + DAY_GROUP + "(?:" + JOIN + DAY_GROUP + ")*))" + EXCLUDE);
    private static final Pattern KOREAN_DATE = Pattern.compile("(\\d{4})\\s*년\\s*(\\d{1,2})\\s*월\\s*(\\d{1,2})\\s*일");
    // 읽기 활동의 인용 제목에만 적용한다. 제외 조건 자체를 인용한 경우에는 그대로 검사한다.
    private static final Pattern QUOTED_TITLE = Pattern.compile(
        "(\"[^\"\\r\\n]+\"|“[^”\\r\\n]+”|‘[^’\\r\\n]+’|'[^'\\r\\n]+')\\s*(?:(?:이라는|라는)\\s*)?"
            + "(?:책\\s*읽기|소설\\s*읽기|독서|읽기)(?=\\s|[.,!?]|(?:에|를|을|는|가|도)(?:\\s|$)|$)");
    private static final Pattern RANGE_EXCLUSION = Pattern.compile(
        "(?:" + DATE + "|" + PARTIAL_DATE + "|" + DAY_GROUP + ")\\s*까지\\s*" + EXCLUDE);
    private static final Pattern RANGE_PREFIX = Pattern.compile("(?:" + DATE + "|" + PARTIAL_DATE + "|" + DAY_GROUP + ")\\s*(?:부터|에서)\\s*$");

    private static final Pattern REQUIRED_ABSOLUTE_DATE = Pattern.compile(
        "(?<![가-힣\\d])(" + DATE + ")\\s*(?:에)?만(?=\\s|[,，.!?]|$)");
    private static final Pattern DEADLINE_CUE = Pattern.compile("까지|마감|기한|제출일|이내|내로|안에|전에");

    record Verified(String schedulingSource, Set<LocalDate> dates, boolean hasExclusionContext) {}

    Verified verify(String source, ParsedTaskResponse parsed, LocalDate requestDate) {
        StringBuilder schedulingSource = new StringBuilder(source);
        Matcher titles = QUOTED_TITLE.matcher(source);
        while (titles.find()) {
            if (EXCLUSION.matcher(titles.group(1)).find() || RANGE_EXCLUSION.matcher(titles.group(1)).find()) {
                mask(schedulingSource, titles.start(1), titles.end(1));
            }
        }

        // 기간 전체 제외는 미지원이다. 개별 날짜·요일 목록은 원문에서 재구성하지 않는다.
        if (RANGE_EXCLUSION.matcher(schedulingSource).find()) throw unsupportedScope();
        Matcher exclusions = EXCLUSION.matcher(schedulingSource.toString());
        boolean hasExclusionContext = !parsed.scopedExclusions().isEmpty() || !parsed.excludedDaysOfWeek().isEmpty();
        boolean hasWeekendAfterNext = false;
        while (exclusions.find()) {
            if (exclusions.group("unsupportedScope") != null
                || RANGE_PREFIX.matcher(schedulingSource.substring(0, exclusions.start())).find()) {
                throw unsupportedScope();
            }
            hasExclusionContext = true;
            String scope = exclusions.group("scope");
            hasWeekendAfterNext |= scope != null && scope.replaceAll("\\s+", "").matches("다다음(?:주)?");
            mask(schedulingSource, exclusions.start(), exclusions.end());
        }

        // 제외 필드와 별개인 마감 임의 추가 및 필수 시작 날짜 완화 검사는 유지한다.
        if (hasWeekendAfterNext && parsed.deadline() != null && !DEADLINE_CUE.matcher(schedulingSource).find()) {
            throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
        }
        if (hasExclusionContext) {
            Matcher requiredDates = REQUIRED_ABSOLUTE_DATE.matcher(schedulingSource);
            while (requiredDates.find()) {
                if (!Boolean.TRUE.equals(parsed.dateRequired()) || !readDate(requiredDates.group(1)).equals(parsed.preferredDate())) {
                    throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
                }
            }
        }

        var extractedDates = new HashSet<LocalDate>();
        LocalDate monday = requestDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        for (var exclusion : parsed.scopedExclusions()) {
            if (exclusion.scope() == Scope.DATE) {
                extractedDates.add(exclusion.date());
            } else {
                LocalDate first = exclusion.scope() == Scope.NEXT_WEEK ? monday.plusWeeks(1) : monday;
                exclusion.daysOfWeek().forEach(day -> extractedDates.add(first.plusDays(day.getValue() - 1)));
            }
        }
        return new Verified(schedulingSource.toString(), Set.copyOf(extractedDates), hasExclusionContext);
    }

    private LocalDate readDate(String date) {
        Matcher korean = KOREAN_DATE.matcher(date);
        try {
            return korean.matches()
                ? LocalDate.of(Integer.parseInt(korean.group(1)), Integer.parseInt(korean.group(2)), Integer.parseInt(korean.group(3)))
                : LocalDate.parse(date);
        } catch (DateTimeException invalidDate) {
            throw new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
        }
    }

    private void mask(StringBuilder source, int start, int end) {
        source.replace(start, end, " ".repeat(end - start));
    }

    private LlmException unsupportedScope() {
        return new LlmException(LlmException.ReasonCode.SCOPED_WEEKDAY_EXCLUSION_UNSUPPORTED);
    }
}
