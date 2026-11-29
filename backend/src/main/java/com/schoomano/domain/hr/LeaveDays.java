package com.schoomano.domain.hr;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;

/**
 * How many leave days a request uses. Sundays and the school's holidays are not leave days; a half day is exactly
 * 0.5 and only for one working date.
 */
public final class LeaveDays {

    private LeaveDays() {
    }

    public static boolean isWorkingDay(LocalDate day, Set<LocalDate> holidays) {
        return day.getDayOfWeek() != DayOfWeek.SUNDAY && !holidays.contains(day);
    }

    /** Working days from..to inclusive. */
    public static long workingDays(LocalDate from, LocalDate to, Set<LocalDate> holidays) {
        return from.datesUntil(to.plusDays(1)).filter(d -> isWorkingDay(d, holidays)).count();
    }

    /** The days a request uses: 0.5 for a half day, otherwise the working days of the range. */
    public static BigDecimal count(LocalDate from, LocalDate to, boolean halfDay, Set<LocalDate> holidays) {
        if (halfDay) {
            return isWorkingDay(from, holidays) && from.equals(to) ? new BigDecimal("0.5") : BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(workingDays(from, to, holidays));
    }
}
