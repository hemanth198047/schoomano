package com.schoomano.domain.fees;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A one-page, text-only PDF in the standard Helvetica fonts, enough for a receipt. It needs no library and loads no fonts,
 * images or scripts. Characters outside Latin-1 become "?", and the rupee sign is written "Rs.".
 */
public final class SimplePdf {

    public record Line(String text, int size, boolean bold) { }

    private SimplePdf() { }

    /** The lines on one page, or on as many pages as they need (a new page starts when the next line would fall below the margin). */
    public static byte[] page(List<Line> lines) {
        return document(lines);
    }

    public static byte[] document(List<Line> lines) {
        List<StringBuilder> pages = new ArrayList<>();
        StringBuilder content = new StringBuilder();
        int y = 800;
        for (Line l : lines) {
            int need = l.text().isEmpty() ? l.size() / 2 + 6 : l.size() + 8;
            if (y - need < 56 && y < 800) {
                pages.add(content);
                content = new StringBuilder();
                y = 800;
                if (l.text().isEmpty()) {
                    continue;
                }
            }
            if (l.text().isEmpty()) {
                y -= need;
                continue;
            }
            content.append("BT /").append(l.bold() ? "F2" : "F1").append(' ').append(l.size()).append(" Tf 56 ").append(y)
                .append(" Td (").append(escape(l.text())).append(") Tj ET\n");
            y -= need;
        }
        pages.add(content);
        int n = pages.size();
        List<byte[]> objects = new ArrayList<>();
        objects.add(obj("<< /Type /Catalog /Pages 2 0 R >>"));
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < n; i++) {
            kids.append(5 + 2 * i).append(" 0 R ");
        }
        objects.add(obj("<< /Type /Pages /Kids [" + kids.toString().trim() + "] /Count " + n + " >>"));
        objects.add(obj("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"));
        objects.add(obj("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>"));
        for (int i = 0; i < n; i++) {
            objects.add(obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents " + (6 + 2 * i) + " 0 R >>"));
            byte[] stream = pages.get(i).toString().getBytes(StandardCharsets.ISO_8859_1);
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            body.writeBytes(("<< /Length " + stream.length + " >>\nstream\n").getBytes(StandardCharsets.ISO_8859_1));
            body.writeBytes(stream);
            body.writeBytes("endstream".getBytes(StandardCharsets.ISO_8859_1));
            objects.add(body.toByteArray());
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("%PDF-1.4\n".getBytes(StandardCharsets.ISO_8859_1));
        int[] offsets = new int[objects.size()];
        for (int i = 0; i < objects.size(); i++) {
            offsets[i] = out.size();
            out.writeBytes(((i + 1) + " 0 obj\n").getBytes(StandardCharsets.ISO_8859_1));
            out.writeBytes(objects.get(i));
            out.writeBytes("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        }
        int xref = out.size();
        StringBuilder x = new StringBuilder("xref\n0 ").append(objects.size() + 1).append("\n0000000000 65535 f \n");
        for (int off : offsets) {
            x.append(String.format("%010d 00000 n \n", off));
        }
        x.append("trailer\n<< /Size ").append(objects.size() + 1).append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.writeBytes(x.toString().getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static byte[] obj(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.replace("₹", "Rs. ").toCharArray()) {
            if (c == '(' || c == ')' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c >= 32 && c < 127) {
                sb.append(c);
            } else {
                sb.append('?');
            }
        }
        return sb.toString();
    }
}
