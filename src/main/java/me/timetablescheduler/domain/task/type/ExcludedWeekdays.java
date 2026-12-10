package me.timetablescheduler.domain.task.type;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Set;

public final class ExcludedWeekdays {

    private ExcludedWeekdays() {
    }

    public static boolean conflicts(Set<DayOfWeek> excluded, LocalDate date, DayOfWeek day,
        LocalDate first, LocalDate last, LocalDate deadline, Boolean dateRequired) {
        if (excluded.isEmpty()) {
            return false;
        }
        if (excluded.size() == DayOfWeek.values().length) {
            return true;
        }

        // 기존 데이터에서 null인 날짜 필수 플래그도 추천 정책과 동일하게 해석한다.
        if (conflictsWithRequiredDate(excluded, date, day, dateRequired)) {
            return true;
        }
        if (first == null || last == null) {
            return false;
        }
        LocalDate end = deadline != null && deadline.isBefore(last) ? deadline : last;
        long daysToCheck = Math.min(DayOfWeek.values().length, ChronoUnit.DAYS.between(first, end) + 1);
        for (int offset = 0; offset < daysToCheck; offset++) {
            if (!excluded.contains(first.plusDays(offset).getDayOfWeek())) {
                return false;
            }
        }
        return true;
    }

    public static boolean conflictsWithRequiredDate(Set<DayOfWeek> excluded, LocalDate date, DayOfWeek day,
        Boolean dateRequired) {
        return !Boolean.FALSE.equals(dateRequired)
            && (date != null && excluded.contains(date.getDayOfWeek()) || day != null && excluded.contains(day));
    }
}
