package com.schoomano.domain.fees;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.schoomano.domain.fees.Concessions.Concession;
import com.schoomano.domain.fees.Concessions.Line;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ConcessionsTest {

    private static final UUID TUITION = UUID.randomUUID();
    private static final UUID BUS = UUID.randomUUID();

    private static List<Line> lines() {
        return List.of(new Line(TUITION, "Tuition", 4_500_000), new Line(BUS, "Bus", 600_000));
    }

    @Test
    void noConcessionLeavesTheInvoiceAlone() {
        var r = Concessions.apply(lines(), List.of());
        assertEquals(lines(), r.lines());
        assertEquals(0, r.discountPaise());
    }

    @Test
    void aPercentageForAllHeadsTakesItOffEveryLine() {
        var r = Concessions.apply(lines(), List.of(new Concession(null, 25, null)));
        assertEquals(3_375_000, r.lines().get(0).amountPaise());
        assertEquals(450_000, r.lines().get(1).amountPaise());
        assertEquals(1_275_000, r.discountPaise());
        assertTrue(r.lines().get(0).description().endsWith("(concession applied)"));
    }

    @Test
    void aPercentageIsRoundedToTheNearestPaisa() {
        // 13% of 333 paise = 43.29, so 43 comes off.
        var r = Concessions.apply(List.of(new Line(null, "Odd", 333)), List.of(new Concession(null, 13, null)));
        assertEquals(333 - 43, r.lines().get(0).amountPaise());
    }

    @Test
    void aFixedAmountForOneHeadOnlyTouchesThatHead() {
        var r = Concessions.apply(lines(), List.of(new Concession(BUS, null, 200_000L)));
        assertEquals(4_500_000, r.lines().get(0).amountPaise());
        assertEquals(400_000, r.lines().get(1).amountPaise());
        assertEquals(200_000, r.discountPaise());
    }

    @Test
    void aFixedAmountIsUsedUpAcrossLinesInOrder() {
        var r = Concessions.apply(lines(), List.of(new Concession(null, null, 5_000_000L)));
        assertEquals(1, r.lines().size());
        assertEquals(BUS, r.lines().get(0).feeHeadId());
        assertEquals(100_000, r.lines().get(0).amountPaise());
        assertEquals(5_000_000, r.discountPaise());
    }

    @Test
    void aHeadConcessionComesFirstThenTheAllHeadsOneTakesWhatIsLeft() {
        var r = Concessions.apply(lines(), List.of(new Concession(null, 50, null), new Concession(TUITION, null, 500_000L)));
        assertEquals(2_000_000, r.lines().get(0).amountPaise());
        assertEquals(300_000, r.lines().get(1).amountPaise());
    }

    @Test
    void aFullWaiverLeavesNoLines() {
        var r = Concessions.apply(lines(), List.of(new Concession(null, 100, null)));
        assertTrue(r.lines().isEmpty());
        assertEquals(5_100_000, r.discountPaise());
    }

    @Test
    void aLongDescriptionIsLeftAsItIs() {
        String d = "x".repeat(115);
        var r = Concessions.apply(List.of(new Line(null, d, 1000)), List.of(new Concession(null, 10, null)));
        assertEquals(d, r.lines().get(0).description());
        assertEquals(900, r.lines().get(0).amountPaise());
    }
}
