package me.timetablescheduler.domain.task.type;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Set;

public final class DateExclusions {

    private DateExclusions() {
    }

    public static boolean excludes(Set<DayOfWeek> weekdays, Set<LocalDate> dates, LocalDate date) {
        return weekdays.contains(date.getDayOfWeek()) || dates.contains(date);
    }

    public static boolean conflictsWithRequiredDate(Set<DayOfWeek> weekdays, Set<LocalDate> dates,
        LocalDate date, DayOfWeek day, Boolean dateRequired) {
        return !Boolean.FALSE.equals(dateRequired)
            && (date != null && excludes(weekdays, dates, date) || day != null && weekdays.contains(day));
    }

    public static boolean conflicts(Set<DayOfWeek> weekdays, Set<LocalDate> dates,
        LocalDate date, DayOfWeek day, LocalDate first, LocalDate last, LocalDate deadline, Boolean dateRequired) {
        if (weekdays.isEmpty() && dates.isEmpty()) return false;
        if (weekdays.size() == DayOfWeek.values().length
            || conflictsWithRequiredDate(weekdays, dates, date, day, dateRequired)) return true;
        if (first == null || last == null) return false;

        LocalDate end = deadline != null && deadline.isBefore(last) ? deadline : last;
        DayOfWeek requiredDay = Boolean.FALSE.equals(dateRequired) ? null : day;
        if (!Boolean.FALSE.equals(dateRequired) && date != null) {
            return date.isBefore(first) || date.isAfter(end);
        }
        for (DayOfWeek weekday : DayOfWeek.values()) {
            if (weekdays.contains(weekday) || requiredDay != null && weekday != requiredDay) continue;
            // 비교를 일수로 하면 아주 긴 범위에서도 날짜를 하나씩 순회하지 않는다.
            long offset = Math.floorMod(weekday.getValue() - first.getDayOfWeek().getValue(), 7);
            long daysLeft = ChronoUnit.DAYS.between(first, end) - offset;
            if (daysLeft < 0) continue;
            long occurrences = daysLeft / 7 + 1;
            long excluded = dates.stream()
                .filter(candidate -> candidate.getDayOfWeek() == weekday
                    && !candidate.isBefore(first) && !candidate.isAfter(end))
                .count();
            if (occurrences > excluded) return false;
        }
        return true;
    }
}
