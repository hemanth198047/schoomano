package com.schoomano.domain.fees;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class SimplePdfTest {

    @Test
    void writesAValidSinglePageFileWhoseOffsetsPointAtTheirObjects() {
        byte[] pdf = SimplePdf.page(List.of(new SimplePdf.Line("Receipt", 18, true), new SimplePdf.Line("", 10, false), new SimplePdf.Line("Total Rs. 10.00", 11, false)));
        String s = new String(pdf, StandardCharsets.ISO_8859_1);
        assertTrue(s.startsWith("%PDF-1.4"));
        assertTrue(s.trim().endsWith("%%EOF"));
        int start = Integer.parseInt(s.substring(s.lastIndexOf("startxref") + 10).split("\n")[0].trim());
        assertTrue(s.substring(start).startsWith("xref"));
        String[] rows = s.substring(start).split("\n");
        for (int i = 1; i <= 6; i++) {
            int off = Integer.parseInt(rows[2 + i].substring(0, 10));
            assertTrue(s.substring(off).startsWith(i + " 0 obj"), "object " + i);
        }
        int len = Integer.parseInt(s.replaceAll("(?s).*<< /Length (\\d+) >>.*", "$1"));
        int from = s.indexOf("stream\n") + 7;
        assertEquals("endstream", s.substring(from + len, from + len + 9));
    }

    @Test
    void keepsTextFromBreakingOutOfItsString() {
        assertEquals("a\\(b\\)\\\\c", SimplePdf.escape("a(b)\\c"));
        assertEquals("Rs. 5 ?", SimplePdf.escape("₹5 क"));
    }

    @Test
    void startsANewPageWhenTheLinesRunOut() {
        java.util.List<SimplePdf.Line> lines = new java.util.ArrayList<>();
        for (int i = 0; i < 120; i++) {
            lines.add(new SimplePdf.Line("Line " + i, 11, false));
        }
        String s = new String(SimplePdf.document(lines), StandardCharsets.ISO_8859_1);
        int pages = Integer.parseInt(s.replaceAll("(?s).*/Count (\\d+) .*", "$1"));
        assertTrue(pages >= 3, "120 lines need several pages, got " + pages);
        assertTrue(s.contains("(Line 0)") && s.contains("(Line 119)"));
        int start = Integer.parseInt(s.substring(s.lastIndexOf("startxref") + 10).split("\n")[0].trim());
        String[] rows = s.substring(start).split("\n");
        for (int i = 1; i <= 4 + 2 * pages; i++) {
            int off = Integer.parseInt(rows[2 + i].substring(0, 10));
            assertTrue(s.substring(off).startsWith(i + " 0 obj"), "object " + i);
        }
    }
}
