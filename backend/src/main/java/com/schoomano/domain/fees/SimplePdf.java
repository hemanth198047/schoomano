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

    public static byte[] page(List<Line> lines) {
        StringBuilder content = new StringBuilder();
        int y = 800;
        for (Line l : lines) {
            if (l.text().isEmpty()) {
                y -= l.size() / 2 + 6;
                continue;
            }
            content.append("BT /").append(l.bold() ? "F2" : "F1").append(' ').append(l.size()).append(" Tf 56 ").append(y)
                .append(" Td (").append(escape(l.text())).append(") Tj ET\n");
            y -= l.size() + 8;
        }
        byte[] stream = content.toString().getBytes(StandardCharsets.ISO_8859_1);
        List<byte[]> objects = new ArrayList<>();
        objects.add(obj("<< /Type /Catalog /Pages 2 0 R >>"));
        objects.add(obj("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"));
        objects.add(obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 4 0 R /F2 5 0 R >> >> /Contents 6 0 R >>"));
        objects.add(obj("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"));
        objects.add(obj("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>"));
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(("<< /Length " + stream.length + " >>\nstream\n").getBytes(StandardCharsets.ISO_8859_1));
        body.writeBytes(stream);
        body.writeBytes("endstream".getBytes(StandardCharsets.ISO_8859_1));
        objects.add(body.toByteArray());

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
