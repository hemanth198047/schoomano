package com.schoomano.domain.fees;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.schoomano.domain.fees.Instalments.Line;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InstalmentsTest {

    private static final UUID TUITION = UUID.randomUUID();

    @Test
    void oneInstalmentLeavesTheLinesAlone() {
        var in = List.of(new Line(TUITION, "Tuition", 4_500_000));
        assertEquals(List.of(in), Instalments.split(in, 1));
    }

    @Test
    void anEvenAmountIsSplitEqually() {
        var r = Instalments.split(List.of(new Line(TUITION, "Tuition", 4_500_000)), 3);
        assertEquals(3, r.size());
        assertTrue(r.stream().allMatch(l -> l.get(0).amountPaise() == 1_500_000));
        assertEquals("Tuition (instalment 2 of 3)", r.get(1).get(0).description());
    }

    @Test
    void extraPaiseGoToTheEarliestInstalmentsAndNothingIsLost() {
        var r = Instalments.split(List.of(new Line(TUITION, "Tuition", 100_001)), 3);
        assertEquals(List.of(33_334L, 33_334L, 33_333L), r.stream().map(l -> l.get(0).amountPaise()).toList());
        assertEquals(100_001, r.stream().mapToLong(l -> l.get(0).amountPaise()).sum());
    }

    @Test
    void everyLineIsSplitSeparately() {
        var r = Instalments.split(List.of(new Line(TUITION, "Tuition", 1000), new Line(null, "Bus", 601)), 4);
        assertEquals(2, r.get(0).size());
        assertEquals(1000, r.stream().flatMap(List::stream).filter(l -> l.description().startsWith("Tuition")).mapToLong(Line::amountPaise).sum());
        assertEquals(601, r.stream().flatMap(List::stream).filter(l -> l.description().startsWith("Bus")).mapToLong(Line::amountPaise).sum());
    }

    @Test
    void aLineSmallerThanTheCountStaysWholeInTheFirstInstalment() {
        var r = Instalments.split(List.of(new Line(TUITION, "Tiny", 2)), 4);
        assertEquals(2, r.get(0).get(0).amountPaise());
        assertTrue(r.get(1).isEmpty() && r.get(2).isEmpty() && r.get(3).isEmpty());
    }

    @Test
    void aLongDescriptionIsNotPushedPastTheLimit() {
        String long119 = "x".repeat(119);
        var r = Instalments.split(List.of(new Line(TUITION, long119, 1000)), 2);
        assertEquals(long119, r.get(0).get(0).description());
    }

    @Test
    void theCountMustBeOneToTwelve() {
        var in = List.of(new Line(TUITION, "Tuition", 1000));
        assertThrows(IllegalArgumentException.class, () -> Instalments.split(in, 0));
        assertThrows(IllegalArgumentException.class, () -> Instalments.split(in, 13));
    }
}
