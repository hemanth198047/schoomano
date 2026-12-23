package com.schoomano.domain.assessment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** B158: the year's percentage is the term percentages combined by the weights the school set (they add up to 100). */
public final class AnnualWeighting {

    private AnnualWeighting() { }

    public record Term(int weightPercent, BigDecimal percent) { }

    /** Returns the weighted percentage to two places; the weights must add up to exactly 100. */
    public static BigDecimal combine(List<Term> terms) {
        if (terms.isEmpty() || terms.stream().mapToInt(Term::weightPercent).sum() != 100) {
            throw new IllegalArgumentException("term weights must add up to 100");
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (Term t : terms) {
            sum = sum.add(t.percent().multiply(BigDecimal.valueOf(t.weightPercent())));
        }
        return sum.divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }
}
