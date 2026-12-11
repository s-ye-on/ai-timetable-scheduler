package me.timetablescheduler.domain.llm.dto;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Set;

public record ScopedExclusion(Scope scope, List<DayOfWeek> daysOfWeek, LocalDate date) {

    public enum Scope { THIS_WEEK, NEXT_WEEK, DATE }

    public static LocalDate saturdayOfWeekAfterNext(LocalDate requestDate) {
        return requestDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            .plusWeeks(2).with(DayOfWeek.SATURDAY);
    }

    public ScopedExclusion {
        daysOfWeek = List.copyOf(daysOfWeek);
        if (scope == null || Set.copyOf(daysOfWeek).size() != daysOfWeek.size()
            || (scope == Scope.DATE ? date == null || !daysOfWeek.isEmpty()
                : date != null || daysOfWeek.isEmpty())) {
            throw new IllegalArgumentException("Invalid scoped exclusion");
        }
    }
}
