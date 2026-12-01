package com.schoomano.domain.fees;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * How a child's running concessions lower the lines of an invoice about to be issued. Pure arithmetic in whole paise.
 * A concession for one fee head comes off that head's lines first; a concession for all heads then comes off what is left.
 * A percentage is taken line by line and rounded to the nearest paisa; a fixed amount is used up across the lines in order.
 * A line that falls to nothing is left off the invoice.
 */
public final class Concessions {

    public record Line(UUID feeHeadId, String description, long amountPaise) { }

    /** feeHeadId null means "all heads". Exactly one of percent and fixedPaise is set. */
    public record Concession(UUID feeHeadId, Integer percent, Long fixedPaise) { }

    public record Result(List<Line> lines, long discountPaise) { }

    static final String NOTE = " (concession applied)";

    private Concessions() { }

    public static Result apply(List<Line> lines, List<Concession> concessions) {
        long[] amounts = lines.stream().mapToLong(Line::amountPaise).toArray();
        for (boolean forAll : new boolean[] {false, true}) {
            for (Concession c : concessions) {
                if ((c.feeHeadId() == null) != forAll) {
                    continue;
                }
                long fixedLeft = c.fixedPaise() == null ? 0 : c.fixedPaise();
                for (int i = 0; i < amounts.length; i++) {
                    boolean matches = forAll || c.feeHeadId().equals(lines.get(i).feeHeadId());
                    if (!matches || amounts[i] == 0) {
                        continue;
                    }
                    long discount;
                    if (c.percent() != null) {
                        discount = (amounts[i] * c.percent() + 50) / 100;
                    } else {
                        discount = Math.min(fixedLeft, amounts[i]);
                        fixedLeft -= discount;
                    }
                    amounts[i] -= discount;
                }
            }
        }
        List<Line> out = new ArrayList<>();
        long total = 0;
        for (int i = 0; i < amounts.length; i++) {
            Line l = lines.get(i);
            total += l.amountPaise() - amounts[i];
            if (amounts[i] == 0) {
                continue;
            }
            boolean reduced = amounts[i] != l.amountPaise();
            String d = reduced && l.description().length() + NOTE.length() <= 120 ? l.description() + NOTE : l.description();
            out.add(new Line(l.feeHeadId(), d, amounts[i]));
        }
        return new Result(List.copyOf(out), total);
    }
}
