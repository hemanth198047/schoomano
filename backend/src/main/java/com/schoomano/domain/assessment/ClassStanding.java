package com.schoomano.domain.assessment;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Where each child stands in the class for a term, from the overall percentages already shown on their cards.
 * Rank is "competition" ranking: children on the same percentage share a rank and the next rank is skipped
 * (1, 2, 2, 4). The class average is the plain average of the overall percentages, to one decimal, half up.
 */
public final class ClassStanding {

    public record Standing(int rank, int size, BigDecimal classAverage) { }

    private ClassStanding() {
    }

    /** One entry per input, in the same order. Empty input gives an empty list. */
    public static List<Standing> of(List<BigDecimal> overallPercents) {
        int n = overallPercents.size();
        if (n == 0) {
            return List.of();
        }
        BigDecimal sum = overallPercents.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal average = sum.divide(BigDecimal.valueOf(n), MathContext.DECIMAL128).setScale(1, RoundingMode.HALF_UP);
        List<Standing> out = new ArrayList<>();
        for (BigDecimal mine : overallPercents) {
            long better = overallPercents.stream().filter(o -> o.compareTo(mine) > 0).count();
            out.add(new Standing((int) better + 1, n, average));
        }
        return out;
    }
}
