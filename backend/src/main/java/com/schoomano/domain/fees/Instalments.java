package com.schoomano.domain.fees;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Splits what a child owes into equal monthly instalments, line by line, in whole paise. A line that does not divide evenly
 * gives its extra paise to the earliest instalments, so the instalments always add back to the original. A line smaller than
 * the number of instalments is not split: the first instalment takes it whole. An instalment left with no lines is empty.
 */
public final class Instalments {

    public static final int MAX = 12;

    public record Line(UUID feeHeadId, String description, long amountPaise) { }

    private Instalments() { }

    /** Returns exactly {@code count} lists, in due order. A count of 1 returns the lines unchanged. */
    public static List<List<Line>> split(List<Line> lines, int count) {
        if (count < 1 || count > MAX) {
            throw new IllegalArgumentException("instalments must be between 1 and " + MAX);
        }
        List<List<Line>> out = new ArrayList<>();
        for (int k = 0; k < count; k++) {
            out.add(new ArrayList<>());
        }
        for (Line l : lines) {
            if (count == 1) {
                out.get(0).add(l);
            } else if (l.amountPaise() < count) {
                out.get(0).add(label(l, l.amountPaise(), 1, count));
            } else {
                long base = l.amountPaise() / count;
                long extra = l.amountPaise() % count;
                for (int k = 0; k < count; k++) {
                    out.get(k).add(label(l, base + (k < extra ? 1 : 0), k + 1, count));
                }
            }
        }
        return out.stream().<List<Line>>map(List::copyOf).toList();
    }

    private static Line label(Line l, long amount, int k, int count) {
        String note = " (instalment " + k + " of " + count + ")";
        String d = l.description().length() + note.length() <= 120 ? l.description() + note : l.description();
        return new Line(l.feeHeadId(), d, amount);
    }
}
