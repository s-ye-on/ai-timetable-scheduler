package me.timetablescheduler.domain.llm.evaluation;

import static me.timetablescheduler.domain.llm.evaluation.EvaluationSupport.list;
import static me.timetablescheduler.domain.llm.evaluation.EvaluationSupport.map;
import static me.timetablescheduler.domain.llm.evaluation.EvaluationSupport.text;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Collectors;

final class HoldoutMetrics {
    private HoldoutMetrics() {}

    static Map<String, Object> evaluate(Map<String, Object> testCase, Map<String, Object> result) {
        var expected = map(testCase.get("javaExpected"));
        var actual = map(result.get("actualJava"));
        boolean expectedAccept = Boolean.TRUE.equals(expected.get("taskCreatable"));
        boolean created = Boolean.TRUE.equals(actual.get("taskCreatable"));
        boolean rejected = actual.get("validationHttpStatus") instanceof Number status
            && status.intValue() >= 400 && status.intValue() < 500;
        var required = list(testCase.get("requiredConditions")).stream().map(EvaluationSupport::text).toList();
        var expectedFields = map(expected.get("normalized"));
        var actualFields = map(actual.get("normalized"));
        List<String> changed = created ? required.stream()
            .filter(field -> !actualFields.containsKey(field)
                || !GoldenScorer.equivalent(field, expectedFields.get(field), actualFields.get(field)))
            .toList() : List.of();
        return Map.of(
            "group", text(testCase.get("group")),
            "expectedAccept", expectedAccept,
            "outcome", created ? "CREATED" : rejected ? "REJECTED" : "NOT_EVALUATED",
            "requiredConditions", required,
            "changedRequiredConditions", changed,
            "notEvaluatedCause", created || rejected ? "" : unavailableCause(result, actual),
            "rejectionCodeMismatch", !expectedAccept && rejected && !Objects.equals(expected.get("errorCode"), actual.get("errorCode"))
        );
    }

    static Map<String, Object> summarize(List<Map<String, Object>> rows) {
        var normal = rows.stream().filter(row -> Boolean.TRUE.equals(row.get("expectedAccept"))).toList();
        var blocked = rows.stream().filter(row -> Boolean.FALSE.equals(row.get("expectedAccept"))).toList();
        var required = normal.stream().filter(row -> !list(row.get("requiredConditions")).isEmpty()).toList();
        return Map.of(
            "normalRejected", tally(normal, row -> "REJECTED".equals(row.get("outcome"))),
            "blockedAccepted", tally(blocked, row -> "CREATED".equals(row.get("outcome"))),
            "acceptedWithChangedRequiredConditions", tally(required, row -> !list(row.get("changedRequiredConditions")).isEmpty()),
            "rejectionCodeMismatch", tally(blocked.stream().filter(row -> "REJECTED".equals(row.get("outcome"))).toList(),
                row -> Boolean.TRUE.equals(row.get("rejectionCodeMismatch"))),
            "notEvaluated", tally(rows, row -> "NOT_EVALUATED".equals(row.get("outcome"))),
            "notEvaluatedByCause", rows.stream().filter(row -> "NOT_EVALUATED".equals(row.get("outcome")))
                .collect(Collectors.groupingBy(row -> text(row.get("notEvaluatedCause")), Collectors.counting()))
        );
    }

    private static String unavailableCause(Map<String, Object> result, Map<String, Object> actual) {
        if (result.get("failure") instanceof String failure) return failure;
        if (actual.get("errorCode") instanceof String error) return error;
        return "DTO_NOT_PARSED";
    }

    private static Map<String, Object> tally(List<Map<String, Object>> rows, Predicate<Map<String, Object>> matches) {
        return Map.of("count", rows.stream().filter(matches).count(), "denominator", rows.size(),
            "notEvaluated", rows.stream().filter(row -> "NOT_EVALUATED".equals(row.get("outcome"))).count());
    }
}
