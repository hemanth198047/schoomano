package com.schoomano.domain.assessment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class ClassStandingTest {

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void tiesShareARankAndTheNextRankIsSkipped() {
        var s = ClassStanding.of(List.of(d("90.0"), d("85.5"), d("85.5"), d("70.0")));
        assertEquals(List.of(1, 2, 2, 4), s.stream().map(ClassStanding.Standing::rank).toList());
        assertEquals(4, s.get(0).size());
    }

    @Test
    void averageIsRoundedHalfUpToOneDecimal() {
        // (90.0 + 85.5 + 85.5 + 70.0) / 4 = 82.75 -> 82.8
        assertEquals(d("82.8"), ClassStanding.of(List.of(d("90.0"), d("85.5"), d("85.5"), d("70.0"))).get(0).classAverage());
    }

    @Test
    void aSingleChildIsFirstAndEmptyGivesNothing() {
        var one = ClassStanding.of(List.of(d("40.0")));
        assertEquals(1, one.get(0).rank());
        assertEquals(d("40.0"), one.get(0).classAverage());
        assertTrue(ClassStanding.of(List.of()).isEmpty());
    }
}
