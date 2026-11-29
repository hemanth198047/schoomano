package com.schoomano.domain.hr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LeaveDaysTest {

    // 2027-01-24 is a Sunday; 2027-01-26 (Republic Day) is a Tuesday.
    static final LocalDate SUN = LocalDate.parse("2027-01-24");
    static final LocalDate MON = LocalDate.parse("2027-01-25");
    static final LocalDate TUE = LocalDate.parse("2027-01-26");
    static final LocalDate WED = LocalDate.parse("2027-01-27");
    static final Set<LocalDate> HOLIDAYS = Set.of(TUE);

    @Test
    void sundaysAndHolidaysAreNotLeaveDays() {
        assertEquals(1, LeaveDays.workingDays(SUN, TUE, HOLIDAYS));
        assertEquals(2, LeaveDays.workingDays(MON, WED, HOLIDAYS));
        assertEquals(3, LeaveDays.workingDays(MON, WED, Set.of()));
        assertEquals(0, LeaveDays.workingDays(SUN, SUN, Set.of()));
        assertEquals(0, LeaveDays.workingDays(TUE, TUE, HOLIDAYS));
    }

    @Test
    void aHalfDayIsExactlyHalfAndOnlyForOneWorkingDate() {
        assertEquals(new BigDecimal("0.5"), LeaveDays.count(MON, MON, true, HOLIDAYS));
        assertEquals(BigDecimal.ZERO, LeaveDays.count(MON, WED, true, HOLIDAYS));
        assertEquals(BigDecimal.ZERO, LeaveDays.count(TUE, TUE, true, HOLIDAYS));
        assertEquals(BigDecimal.ZERO, LeaveDays.count(SUN, SUN, true, HOLIDAYS));
    }

    @Test
    void aWholeRequestCountsItsWorkingDays() {
        assertEquals(0, new BigDecimal("2").compareTo(LeaveDays.count(MON, WED, false, HOLIDAYS)));
        assertTrue(LeaveDays.isWorkingDay(MON, HOLIDAYS));
        assertFalse(LeaveDays.isWorkingDay(TUE, HOLIDAYS));
    }
}
