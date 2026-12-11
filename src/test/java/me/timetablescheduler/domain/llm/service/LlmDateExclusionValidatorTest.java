package me.timetablescheduler.domain.llm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import me.timetablescheduler.domain.llm.dto.DateRange;
import me.timetablescheduler.domain.llm.dto.LlmParseRequest;
import me.timetablescheduler.domain.llm.dto.ParsedTaskResponse;
import me.timetablescheduler.domain.llm.dto.ScopedExclusion;
import me.timetablescheduler.domain.llm.dto.ScopedExclusion.Scope;
import me.timetablescheduler.domain.llm.external.OpenAiClient;
import me.timetablescheduler.domain.task.type.DateExclusions;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.LlmException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class LlmDateExclusionValidatorTest {
    private static final LocalDate MONDAY = LocalDate.parse("2026-10-19");
    private static final ScopedExclusion THIS_WEEKEND = new ScopedExclusion(Scope.THIS_WEEK,
        List.of(DayOfWeek.SUNDAY, DayOfWeek.SATURDAY), null);

    @ParameterizedTest
    @MethodSource("요청일_경계")
    void 서울_기준_요청일에_해당하는_토일을_고정한다(LocalDate requestDate, String saturday, String sunday) {
        var result = 분석("이번 주말만 빼고 공부", requestDate, 응답(Set.of(), List.of(THIS_WEEKEND), null, null, false));
        assertThat(result.excludedDates()).containsExactlyInAnyOrder(LocalDate.parse(saturday), LocalDate.parse(sunday));
        assertThat(result.excludedDaysOfWeek()).isEmpty();
        assertThat(result.preferredDateRange()).isNull();
        assertThat(result.dateRequired()).isFalse();
    }

    static Stream<Arguments> 요청일_경계() {
        return Stream.of(
            Arguments.of(MONDAY, "2026-10-24", "2026-10-25"),
            Arguments.of(MONDAY.plusDays(6), "2026-10-24", "2026-10-25"),
            Arguments.of(LocalDate.parse("2026-12-31"), "2027-01-02", "2027-01-03"));
    }

    @ParameterizedTest
    @CsvSource({
        "2026-10-25,2026-11-07,2026-11-08",
        "2026-10-26,2026-11-14,2026-11-15",
        "2026-12-21,2027-01-09,2027-01-10"
    })
    void 다다음_주말은_서울_요청일이_속한_주에서_두_주_뒤의_토일이다(
        LocalDate requestDate, LocalDate saturday, LocalDate sunday) {
        var dates = List.of(제외_날짜(saturday), 제외_날짜(sunday));
        var result = 분석("다다음주 주말만 빼고 공부", requestDate, 응답(Set.of(), dates, null, null, false));
        assertThat(result.excludedDates()).containsExactlyInAnyOrder(saturday, sunday);
        assertThat(result.excludedDaysOfWeek()).isEmpty();
        assertThat(result.preferredDateRange()).isNull();
        assertThat(result.deadline()).isNull();
    }

    @Test
    void 다다음_주말_제외와_무관한_허용_기간이나_마감을_지어내면_차단한다() {
        String source = "다다음 주말만 빼고 공부";
        var saturday = LocalDate.of(2026, 11, 7);
        var sunday = saturday.plusDays(1);
        var dates = List.of(제외_날짜(saturday), 제외_날짜(sunday));
        거절(source, 응답(Set.of(), dates, null, new DateRange(MONDAY, sunday), false));
        var deadline = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, null, null, null, null,
            sunday, null, null, false, false, null, null, null, null, Set.of(), dates, Set.of());
        거절(source, deadline);
        assertThat(분석(source + ", 11월 8일 마감", MONDAY, deadline).deadline()).isEqualTo(sunday);
    }

    private static ScopedExclusion 제외_날짜(LocalDate date) {
        return new ScopedExclusion(Scope.DATE, List.of(), date);
    }

    @Test
    void 한정_제외_외에_시작일이나_허용_기간을_지어내면_거절한다() {
        String source = "이번 주말만 빼고 공부";
        거절(source, 응답(Set.of(), List.of(THIS_WEEKEND), MONDAY, null, false));
        거절(source, 응답(Set.of(), List.of(THIS_WEEKEND), null, new DateRange(MONDAY, MONDAY.plusDays(6)), false));
    }

    @Test
    void 서로_다른_주에서_제외한_요일을_시작일이나_허용_기간으로_바꾸지_않는다() {
        var model = 응답(Set.of(), List.of(
            new ScopedExclusion(Scope.THIS_WEEK, List.of(DayOfWeek.WEDNESDAY), null),
            new ScopedExclusion(Scope.NEXT_WEEK, List.of(DayOfWeek.FRIDAY), null)), null, null, false);
        var result = 분석("이번 주 수요일과 다음 주 금요일은 피해서 운동", MONDAY, model);
        assertThat(result.excludedDates()).containsExactlyInAnyOrder(MONDAY.plusDays(2), MONDAY.plusDays(11));
        assertThat(result.preferredDate()).isNull();
        assertThat(result.preferredDateRange()).isNull();
    }

    @Test
    void 제외한_상대날짜는_시작일로_바꾸지_않는다() {
        LocalDate tomorrow = MONDAY.plusDays(1);
        var raw = 응답(Set.of(), List.of(제외_날짜(tomorrow)), null, null, false);
        var result = 분석("내일은 피해서 공부 1시간", MONDAY, raw);
        assertThat(result.excludedDates()).containsExactly(tomorrow);
        assertThat(result.preferredDate()).isNull();
    }

    @ParameterizedTest
    @CsvSource({"2026-10-19", "2026-10-20"})
    void 오늘을_제외해도_오늘_밤_한_시는_기존_정책대로_다음_날_새벽이다(LocalDate modelDate) {
        LocalDate tomorrow = MONDAY.plusDays(1);
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, modelDate, null, null, null, null,
            null, null, false, false, LocalTime.of(1, 0), null, null, null, Set.of(),
            List.of(제외_날짜(MONDAY)), Set.of());
        var result = 분석("오늘은 빼고 오늘 밤 한 시에 공부", MONDAY, raw);
        assertThat(result.preferredDate()).isEqualTo(tomorrow);
        assertThat(result.preferredStartTime()).isEqualTo(LocalTime.of(1, 0));
        assertThat(result.excludedDates()).containsExactly(MONDAY);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "이번 주 수요일은 피해서 다음 주 수요일에만 공부|2026-10-21|WEDNESDAY|2026-10-28",
        "다다음 주말은 피해서 다음 주 목요일에만 공부|2026-11-07,2026-11-08|THURSDAY|2026-10-29"
    })
    void 제외_날짜와_별도로_말한_필수_요일의_주차를_보존한다(
        String source, String excluded, DayOfWeek required, LocalDate expectedDate) {
        var dates = Stream.of(excluded.split(",")).map(LocalDate::parse).toList();
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, null, required, null,
            null, null, null, null, true, false, null, null, null, null, Set.of(),
            dates.stream().map(LlmDateExclusionValidatorTest::제외_날짜).toList(), Set.of());
        var result = 분석(source, MONDAY, raw);
        assertThat(result.preferredDate()).isEqualTo(expectedDate);
        assertThat(result.dateRequired()).isTrue();
        assertThat(result.excludedDates()).containsExactlyInAnyOrderElementsOf(dates);
    }

    @Test
    void 허용_기간과_마감_문구를_제외_검사에서_가리지_않는다() {
        String source = "이번 주말만 빼고 이번 주 안에 공부. 25일까지";
        var raw = new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, null, null, null, null,
            MONDAY.plusDays(6), null, null, false, false, null, null, null, null,
            Set.of(), List.of(THIS_WEEKEND), Set.of());
        var result = 분석(source, MONDAY, raw);
        assertThat(result.preferredDateRange()).isEqualTo(new DateRange(MONDAY, MONDAY.plusDays(6)));
        assertThat(result.deadline()).isEqualTo(MONDAY.plusDays(6));
        assertThat(result.excludedDates()).hasSize(2);
    }

    @Test
    void 날짜_제외와_요일_제외는_함께_보존한다() {
        LocalDate date = MONDAY.plusDays(3);
        var model = 응답(Set.of(DayOfWeek.SUNDAY), List.of(new ScopedExclusion(Scope.DATE, List.of(), date)), null, null, false);
        var result = 분석("일요일은 빼고, 2026년 10월 22일도 빼고 공부", MONDAY, model);
        assertThat(result.excludedDaysOfWeek()).containsExactly(DayOfWeek.SUNDAY);
        assertThat(result.excludedDates()).containsExactly(date);
        var paraphrase = 분석("일요일과 10월 22일은 피해서 공부", MONDAY, model);
        assertThat(paraphrase.excludedDaysOfWeek()).containsExactly(DayOfWeek.SUNDAY);
        assertThat(paraphrase.excludedDates()).containsExactly(date);
    }

    @Test
    void 인용한_책_제목의_주말은_제외_조건이_아니다() {
        var result = 분석("“주말 빼고 일하는 법” 읽기에 90분 써보고 싶어.", MONDAY,
            응답(Set.of(), List.of(), null, null, false));
        assertThat(result.excludedDates()).isEmpty();
        assertThat(result.excludedDaysOfWeek()).isEmpty();
    }

    @Test
    void 범위가_불명확하거나_지원하지_않는_제외는_차단한다() {
        var model = 응답(Set.of(), List.of(), null, null, false);
        for (String source : List.of("다다음 달 주말만 빼고 공부", "시험 기간 주말만 빼고 공부",
            "2026-10-22부터 2026-10-25까지 제외하고 공부")) {
            거절(source, model);
        }
    }

    @Test
    void 필수_날짜가_제외되면_확인_사유를_반환한다() {
        LocalDate date = MONDAY.plusDays(5);
        var model = 응답(Set.of(), List.of(THIS_WEEKEND), date, null, true);
        assertThatThrownBy(() -> 분석("2026-10-24에만 공부 가능하고 이번 주말만 빼고 추천해 줘", MONDAY, model))
            .isInstanceOfSatisfying(LlmException.class,
                error -> assertThat(error.getReasonCode()).isEqualTo(LlmException.ReasonCode.REQUIRED_DATE_EXCLUDED));
    }

    @Test
    void 한정_제외를_추출했어도_원문의_필수_날짜를_완화하거나_바꾸면_거절한다() {
        String source = "2026-10-24에만 공부 가능하고 이번 주말만 빼고 추천해 줘";
        거절(source, 응답(Set.of(), List.of(THIS_WEEKEND), MONDAY.plusDays(5), null, false));
        거절(source, 응답(Set.of(), List.of(THIS_WEEKEND), MONDAY.plusDays(2), null, true));
    }

    @Test
    void 첫_일주일이_모두_제외돼도_여덟째_날이_가능하면_모순이_아니다() {
        Set<LocalDate> firstWeek = Set.copyOf(MONDAY.datesUntil(MONDAY.plusWeeks(1)).toList());
        assertThat(DateExclusions.conflicts(Set.of(), firstWeek, null, DayOfWeek.MONDAY,
            MONDAY, MONDAY.plusWeeks(1), null, true)).isFalse();
        assertThat(DateExclusions.conflicts(Set.of(), firstWeek, null, DayOfWeek.MONDAY,
            MONDAY, MONDAY.plusWeeks(1), MONDAY.plusDays(6), true)).isTrue();
        assertThat(DateExclusions.conflicts(Set.of(DayOfWeek.MONDAY),
            Set.copyOf(MONDAY.plusDays(1).datesUntil(MONDAY.plusWeeks(1)).toList()),
            null, null, MONDAY, MONDAY.plusDays(6), null, false)).isTrue();
    }

    private void 거절(String source, ParsedTaskResponse model) {
        assertThatThrownBy(() -> 분석(source, MONDAY, model)).isInstanceOfSatisfying(LlmException.class,
            error -> assertThat(error.getExceptionCode()).isEqualTo(ExceptionCode.LLM_CLARIFICATION_REQUIRED));
    }

    private ParsedTaskResponse 분석(String input, LocalDate date, ParsedTaskResponse model) {
        var client = mock(OpenAiClient.class);
        when(client.parseTask(input, date)).thenReturn(model);
        var parser = new LlmParsingService(client, Clock.fixed(date.atTime(14, 59).toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
        return parser.parseTask(new LlmParseRequest(input));
    }

    private static ParsedTaskResponse 응답(Set<DayOfWeek> days, List<ScopedExclusion> scoped,
        LocalDate preferredDate, DateRange range, boolean hard) {
        return new ParsedTaskResponse("공부", TaskCategory.STUDY, 60, preferredDate, null, range,
            null, null, null, null, hard, false, null, null, null, null, days, scoped, Set.of());
    }
}
