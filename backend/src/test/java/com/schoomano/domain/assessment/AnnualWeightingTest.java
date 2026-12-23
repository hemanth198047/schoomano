package com.schoomano.domain.assessment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnnualWeightingTest {

    @Test
    void combinesTermsByTheirWeights() {
        assertEquals(new BigDecimal("76.00"), AnnualWeighting.combine(List.of(
            new AnnualWeighting.Term(40, new BigDecimal("70.00")), new AnnualWeighting.Term(60, new BigDecimal("80.00")))));
        assertEquals(new BigDecimal("66.67"), AnnualWeighting.combine(List.of(new AnnualWeighting.Term(100, new BigDecimal("66.666")))));
    }

    @Test
    void refusesWeightsThatDoNotAddUpToAHundred() {
        assertThrows(IllegalArgumentException.class, () -> AnnualWeighting.combine(List.of(new AnnualWeighting.Term(90, BigDecimal.TEN))));
        assertThrows(IllegalArgumentException.class, () -> AnnualWeighting.combine(List.of()));
    }
}
