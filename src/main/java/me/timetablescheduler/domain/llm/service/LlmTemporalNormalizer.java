package me.timetablescheduler.domain.llm.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import me.timetablescheduler.domain.llm.dto.DateRange;
import me.timetablescheduler.domain.llm.dto.ParsedTaskResponse;
import me.timetablescheduler.domain.recommendation.type.PreferredTimeRange;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.LlmException;

/** LLM의 불변 추출 결과를 요청 시각 기준으로 정규화한다. 추천·충돌 판단은 하지 않는다. */
final class LlmTemporalNormalizer {
    private static final Pattern WEEKDAY = Pattern.compile("[월화수목금토일]요일");
    private static final Pattern DATE_MENTION = Pattern.compile("(?:(이번|다음)\\s*주\\s*)?([월화수목금토일]요일)|(오늘|내일|모레)");
    private static final Pattern WEEK = Pattern.compile("(이번|다음)\\s*주");
    private static final Pattern WEEK_OUTSIDE_WEEKEND = Pattern.compile(WEEK.pattern() + "(?!말|\\s*주말)");
    private static final Pattern WEEK_RANGE = Pattern.compile("(?:이번|다음)\\s*주\\s*(?:안에|안|내에|내|이내|동안|까지|만)");
    private static final Pattern IN_WEEK = Pattern.compile("(?:이번|다음)\\s*주에");
    private static final Pattern ABSOLUTE_DATE = Pattern.compile("\\d{4}[-./]\\d{1,2}[-./]\\d{1,2}|(?:\\d{1,2}\\s*월\\s*)?\\d{1,2}\\s*일");
    private static final Pattern DATE_PERIOD = Pattern.compile("(?:이번|다음)\\s*주\\s*(?:안에|내에|이내|동안|까지|만)"
        + "|(?:요일|\\d{1,2}\\s*일)\\s*(?:부터|까지)|허용\\s*기간|날짜\\s*(?:범위|기간)");
    private static final Pattern OTHER_DATE_PERIOD = Pattern.compile(
        "(?:이번|다음)\\s*달|(?:\\d{1,2}\\s*월|\\d+\\s*일)\\s*(?:동안|이내|안|내|중|까지)");
    private static final Pattern NIGHT_ONE = Pattern.compile("오늘\\s*밤\\s*(?:(?:반드시|꼭|무조건)\\s*)?(?:한|1)\\s*시(?!간)");
    private static final Pattern RECURRENCE = Pattern.compile("매\\s*(?:주|일|월|년)|격주|반복\\s*(?:일정|해|하|등록|설정)");
    private static final Map<String, DayOfWeek> DAYS = Map.of(
        "월요일", DayOfWeek.MONDAY, "화요일", DayOfWeek.TUESDAY, "수요일", DayOfWeek.WEDNESDAY,
        "목요일", DayOfWeek.THURSDAY, "금요일", DayOfWeek.FRIDAY, "토요일", DayOfWeek.SATURDAY, "일요일", DayOfWeek.SUNDAY);

    void validateSupportedRequest(String source) {
        if (RECURRENCE.matcher(source).find()) {
            throw new LlmException(ExceptionCode.UNSUPPORTED_LLM_RECURRENCE);
        }
    }

    ParsedTaskResponse normalize(ParsedTaskResponse raw, LlmDateExclusionValidator.Verified exclusions, LocalDateTime requestedAt) {
        if (raw.relativeStartMode() != null || raw.startOffsetMinutes() != null) {
            return normalizeRelativeStart(raw, exclusions, requestedAt);
        }
        String source = exclusions.schedulingSource();
        if (exclusions.hasExclusionContext()) {
            source = withoutExcludedDateMentions(source, raw, requestedAt.toLocalDate());
        }
        LocalDate date = raw.preferredDate();
        DayOfWeek day = raw.preferredDayOfWeek();
        DateRange range = raw.preferredDateRange();
        PreferredTimeRange band = normalizeTimeRange(raw, source);
        LocalDate today = requestedAt.toLocalDate();
        DayOfWeek sourceDay = requestedWeekday(source);
        Matcher weekMatcher = (exclusions.hasExclusionContext() ? WEEK_OUTSIDE_WEEKEND : WEEK).matcher(source);
        String week = weekMatcher.find() ? weekMatcher.group(1) : null;
        if (weekMatcher.find()) throw clarification();
        boolean weekWithExclusions = exclusions.hasExclusionContext() && sourceDay == null
            && IN_WEEK.matcher(source).find();
        boolean weekRange = WEEK_RANGE.matcher(source).find() || weekWithExclusions;
        boolean absolute = hasRequestedAbsoluteDate(source);

        if (weekRange) {
            LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            if ("다음".equals(week)) monday = monday.plusWeeks(1);
            DateRange calendarWeek = new DateRange(monday, monday.plusDays(6));
            if (exclusions.hasExclusionContext() && range != null && !range.equals(calendarWeek)
                && !DATE_PERIOD.matcher(WEEK_RANGE.matcher(source).replaceAll(" ")).find()
                && !OTHER_DATE_PERIOD.matcher(source).find()) {
                throw clarification();
            }
            // 별도 기간이 추출됐다면 교집합만 허용한다. 명시된 허용 기간을 넓히지 않는다.
            range = intersect(range, calendarWeek);
        }

        if (NIGHT_ONE.matcher(source).find()) {
            if (absolute || week != null || sourceDay != null || !LocalTime.of(1, 0).equals(raw.preferredStartTime())) {
                throw clarification();
            }
            LocalDate target = today.atTime(1, 0).isAfter(requestedAt) ? today : today.plusDays(1);
            if (date != null && !date.equals(today) && !date.equals(target)) throw clarification();
            date = target;
            day = null;
        } else if (sourceDay != null && !absolute) {
            validateExtractedWeekday(raw, sourceDay);
            if (weekRange || (range != null && week == null)) {
                // G05: 요일 선호를 특정 날짜 D로 바꾸면 D 이전의 허용 날짜를 잃는다.
                date = null;
                day = sourceDay;
            } else {
                if (week != null) {
                    LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                    if ("다음".equals(week)) monday = monday.plusWeeks(1);
                    date = monday.plusDays(sourceDay.getValue() - 1);
                    // G39: 주간 날짜 표현만으로 LLM이 추가한 기간은 필수 기간이 아니다.
                    if (!DATE_PERIOD.matcher(source).find()) range = null;
                } else {
                    date = today.with(TemporalAdjusters.nextOrSame(sourceDay));
                    if (raw.preferredStartTime() != null && !date.atTime(raw.preferredStartTime()).isAfter(requestedAt)) {
                        date = date.plusWeeks(1);
                    }
                }
                day = null;
            }
        } else if (sourceDay == null && !absolute) {
            // 날짜만 명시된 상대 표현도 동일한 요청 기준일을 사용한다.
            Matcher relative = Pattern.compile("오늘|내일|모레").matcher(source);
            String expression = null;
            while (relative.find()) {
                if (source.substring(relative.end()).matches("(?s)^\\s*(?:까지|마감).*$")) continue;
                if (expression != null) throw clarification();
                expression = relative.group();
            }
            if (expression != null) {
                date = today.plusDays(expression.equals("내일") ? 1 : expression.equals("모레") ? 2 : 0);
                day = null;
            } else if (exclusions.hasExclusionContext()) {
                // 제외 표현을 가린 뒤 별도의 날짜 조건이 없으면 모델이 만든 날짜나 기간은 수용하지 않는다.
                boolean explicitPeriod = weekRange || DATE_PERIOD.matcher(source).find() || OTHER_DATE_PERIOD.matcher(source).find();
                if (date != null || day != null || (range != null && !explicitPeriod)) throw clarification();
            }
        } else if (sourceDay != null && date != null && date.getDayOfWeek() != sourceDay) {
            throw clarification();
        }

        validateBounds(raw, date, range);
        return new ParsedTaskResponse(raw.title(), raw.category(), raw.durationMinutes(), date, day, range,
            band, raw.deadline(), raw.priority(), raw.description(), raw.dateRequired(), raw.timeRequired(),
            raw.preferredStartTime(), raw.clarificationReason(), raw.relativeStartMode(), raw.startOffsetMinutes(),
            raw.excludedDaysOfWeek()).withExcludedDates(raw.excludedDates());
    }

    private ParsedTaskResponse normalizeRelativeStart(ParsedTaskResponse raw, LlmDateExclusionValidator.Verified exclusions, LocalDateTime requestedAt) {
        if (raw.relativeStartMode() != me.timetablescheduler.domain.llm.dto.RelativeStartMode.EXACT
            || raw.startOffsetMinutes() == null || raw.startOffsetMinutes() <= 0
            || raw.preferredStartTime() != null || raw.dateRequired() == null || raw.timeRequired() == null) {
            throw clarification();
        }
        LocalDateTime target;
        try {
            target = requestedAt.plusMinutes(raw.startOffsetMinutes());
            if (target.getSecond() != 0 || target.getNano() != 0) {
                target = target.withSecond(0).withNano(0).plusMinutes(1);
            }
        } catch (java.time.DateTimeException | ArithmeticException invalidOffset) {
            throw clarification();
        }
        // 상대 간격을 제거한 복사본으로 기존 날짜·주간·마감 정규화를 재사용한다.
        ParsedTaskResponse constraints = normalize(new ParsedTaskResponse(raw.title(), raw.category(), raw.durationMinutes(),
            raw.preferredDate(), raw.preferredDayOfWeek(), raw.preferredDateRange(), raw.preferredTimeRange(),
            raw.deadline(), raw.priority(), raw.description(), raw.dateRequired(), raw.timeRequired(), null,
            raw.clarificationReason(), null, null, raw.excludedDaysOfWeek()).withExcludedDates(raw.excludedDates()), exclusions, requestedAt);
        if ((constraints.preferredDate() != null && !constraints.preferredDate().equals(target.toLocalDate()))
            || (constraints.preferredDayOfWeek() != null && constraints.preferredDayOfWeek() != target.getDayOfWeek())) {
            throw clarification();
        }
        ParsedTaskResponse fixed = new ParsedTaskResponse(raw.title(), raw.category(), raw.durationMinutes(),
            target.toLocalDate(), null, constraints.preferredDateRange(), constraints.preferredTimeRange(),
            raw.deadline(), raw.priority(), raw.description(), true, true, target.toLocalTime(),
            raw.clarificationReason(), raw.relativeStartMode(), raw.startOffsetMinutes(), raw.excludedDaysOfWeek()).withExcludedDates(raw.excludedDates());
        validateBounds(fixed, fixed.preferredDate(), fixed.preferredDateRange());
        return new ParsedTaskResponse(fixed.title(), fixed.category(), fixed.durationMinutes(), fixed.preferredDate(),
            null, fixed.preferredDateRange(), normalizeTimeRange(fixed, exclusions.schedulingSource()), fixed.deadline(), fixed.priority(),
            fixed.description(), true, true, fixed.preferredStartTime(), fixed.clarificationReason(),
            fixed.relativeStartMode(), fixed.startOffsetMinutes(), fixed.excludedDaysOfWeek()).withExcludedDates(fixed.excludedDates());
    }

    // 제외일로 이미 쓰인 날짜 표기를 시작일로 중복 해석하지 않는다.
    private String withoutExcludedDateMentions(String source, ParsedTaskResponse raw, LocalDate today) {
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return DATE_MENTION.matcher(source).replaceAll(match -> {
            String weekday = match.group(2);
            if (weekday == null) {
                if (NIGHT_ONE.matcher(source).region(match.start(), source.length()).lookingAt()) return match.group();
                LocalDate date = today.plusDays(switch (match.group(3)) {
                    case "오늘" -> 0;
                    case "내일" -> 1;
                    default -> 2;
                });
                return raw.excludedDates().contains(date) && !date.equals(raw.preferredDate()) ? " " : match.group();
            }
            DayOfWeek day = DAYS.get(weekday);
            String week = match.group(1);
            LocalDate date = week == null ? today.with(TemporalAdjusters.nextOrSame(day))
                : monday.plusWeeks("다음".equals(week) ? 1 : 0).with(day);
            boolean scopedOut = raw.excludedDates().contains(date);
            if (date.equals(raw.preferredDate())) return match.group();
            if (day == raw.preferredDayOfWeek() && (week == null || !scopedOut
                || source.indexOf(weekday) == source.lastIndexOf(weekday))) {
                return match.group();
            }
            return raw.excludedDaysOfWeek().contains(day) || scopedOut ? " " : match.group();
        });
    }

    private DayOfWeek requestedWeekday(String source) {
        Matcher matcher = WEEKDAY.matcher(source);
        DayOfWeek result = null;
        while (matcher.find()) {
            // 마감 요일을 시작 선호 요일로 바꾸지 않는다.
            String suffix = source.substring(matcher.end());
            if (suffix.matches("(?s)^\\s*(?:까지|마감).*$")) continue;
            if (result != null) throw clarification();
            result = DAYS.get(matcher.group());
        }
        return result;
    }

    private boolean hasRequestedAbsoluteDate(String source) {
        Matcher dates = ABSOLUTE_DATE.matcher(source);
        while (dates.find()) {
            String prefix = source.substring(0, dates.start());
            String suffix = source.substring(dates.end());
            if (prefix.matches("(?s).*마감(?:일)?\\s*(?:은|이|:)?\\s*$")
                || suffix.matches("(?s)^\\s*(?:부터|까지|마감).*$")) continue;
            return true;
        }
        return false;
    }

    private void validateExtractedWeekday(ParsedTaskResponse raw, DayOfWeek sourceDay) {
        if (raw.preferredDayOfWeek() == null && raw.preferredDate() == null) throw clarification();
        if (raw.preferredDayOfWeek() != null && raw.preferredDayOfWeek() != sourceDay) throw clarification();
        if (raw.preferredDate() != null && raw.preferredDate().getDayOfWeek() != sourceDay) throw clarification();
    }

    private PreferredTimeRange normalizeTimeRange(ParsedTaskResponse raw, String source) {
        LocalTime time = raw.preferredStartTime();
        if (time == null) return raw.preferredTimeRange();
        if (time.getSecond() != 0 || time.getNano() != 0) {
            throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
        }
        PreferredTimeRange extracted = raw.preferredTimeRange();
        if (extracted != null && extracted != PreferredTimeRange.ANYTIME && !containsStart(extracted, time)) {
            throw new LlmException(ExceptionCode.INVALID_LLM_PARSE_RESULT);
        }
        // LLM이 모순된 명시 시간대를 누락한 경우도, 자동 추론으로 숨기지 않는다.
        Matcher explicitBand = Pattern.compile("(아침|점심|저녁)\\s*(?:(?:반드시|꼭)\\s*)?(?:\\d|한|두|세|네|다섯|여섯|일곱|여덟|아홉|열)").matcher(source);
        if (explicitBand.find()) {
            PreferredTimeRange requiredBand = switch (explicitBand.group(1)) {
                case "아침" -> PreferredTimeRange.MORNING;
                case "점심" -> PreferredTimeRange.LUNCH;
                default -> PreferredTimeRange.EVENING;
            };
            if (!containsStart(requiredBand, time)) throw clarification();
        }
        for (PreferredTimeRange candidate : PreferredTimeRange.values()) {
            if (candidate != PreferredTimeRange.ANYTIME && containsStart(candidate, time)) return candidate;
        }
        return null;
    }

    private boolean containsStart(PreferredTimeRange range, LocalTime time) {
        return !time.isBefore(range.getStartTime()) && time.isBefore(range.getEndTime());
    }

    private DateRange intersect(DateRange first, DateRange second) {
        if (first == null) return second;
        LocalDate start = first.startDate().isAfter(second.startDate()) ? first.startDate() : second.startDate();
        LocalDate end = first.endDate().isBefore(second.endDate()) ? first.endDate() : second.endDate();
        if (start.isAfter(end)) throw clarification();
        return new DateRange(start, end);
    }

    private void validateBounds(ParsedTaskResponse raw, LocalDate date, DateRange range) {
        if (range != null && raw.deadline() != null && range.startDate().isAfter(raw.deadline())) throw clarification();
        if (Boolean.TRUE.equals(raw.dateRequired()) && date != null
            && ((range != null && (date.isBefore(range.startDate()) || date.isAfter(range.endDate())))
                || (raw.deadline() != null && date.isAfter(raw.deadline())))) throw clarification();
    }

    private LlmException clarification() { return new LlmException(ExceptionCode.LLM_CLARIFICATION_REQUIRED); }
}
