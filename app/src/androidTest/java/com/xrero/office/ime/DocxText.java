package com.xrero.office.ime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Reads a saved .docx the simple way scripts/check_saved.py does: word/document.xml, one line per w:p, the text of
 *  its w:t runs (w:tab -> tab, w:br -> line break). Framework + JDK only. Paragraph direction, Bold and the rest are
 *  checked on the saved file by scripts/ime/docx_check.py (effective direction: paragraph, style chain, then the
 *  document default - a right-to-left blank sets it once in pPrDefault, not on each paragraph). */
final class DocxText {
    final String xml;
    final List<String> paragraphs = new ArrayList<>();

    private static final Pattern P = Pattern.compile("<w:p[ >].*?</w:p>|<w:p/>", Pattern.DOTALL);
    private static final Pattern RUNPART = Pattern.compile("<w:t(?: [^>]*)?>(.*?)</w:t>|<w:tab/>|<w:br/>|<w:t/>",
            Pattern.DOTALL);

    DocxText(byte[] docx) throws IOException {
        String doc = null;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(docx))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                if ("word/document.xml".equals(e.getName())) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = z.read(buf)) > 0) out.write(buf, 0, n);
                    doc = out.toString(StandardCharsets.UTF_8.name());
                    break;
                }
            }
        }
        if (doc == null) throw new IOException("no word/document.xml");
        xml = doc;
        String body = doc;
        int b = doc.indexOf("<w:body>");
        if (b >= 0) body = doc.substring(b);
        Matcher m = P.matcher(body);
        while (m.find()) {
            String p = m.group();
            StringBuilder sb = new StringBuilder();
            Matcher r = RUNPART.matcher(p);
            while (r.find()) {
                String g = r.group();
                if (g.startsWith("<w:tab")) sb.append('\t');
                else if (g.startsWith("<w:br")) sb.append('\n');
                else if (r.group(1) != null) sb.append(unescape(r.group(1)));
            }
            paragraphs.add(sb.toString());
        }
    }

    String text() {
        return String.join("\n", paragraphs);
    }

    private static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&amp;", "&");
    }
}
