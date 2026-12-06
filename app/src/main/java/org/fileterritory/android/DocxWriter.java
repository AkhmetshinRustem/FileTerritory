package org.fileterritory.android;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Streams recognized text into a minimal WordprocessingML package. */
final class DocxWriter implements AutoCloseable {
    static final String MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private final ZipOutputStream zip;
    private final BufferedWriter xml;
    private int pageCount;

    DocxWriter(OutputStream output) throws IOException {
        zip = new ZipOutputStream(output, StandardCharsets.UTF_8);
        try {
            part("[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                        <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                        <Default Extension="xml" ContentType="application/xml"/>
                        <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                    </Types>
                    """);
            part("_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                        <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                    </Relationships>
                    """);
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            xml = new BufferedWriter(new OutputStreamWriter(zip, StandardCharsets.UTF_8));
            xml.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>");
        } catch (IOException | RuntimeException failure) {
            try { zip.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    void page(String content) throws IOException {
        boolean newPage = pageCount++ > 0;
        String[] lines = content.strip().split("\\R", -1);
        openParagraph(newPage);
        boolean hasText = false, separator = false;
        for (String line : lines) {
            if (line.isBlank()) { separator = hasText; continue; }
            if (separator) {
                xml.write("</w:p>");
                openParagraph(false);
                separator = false;
            } else if (hasText) xml.write("<w:r><w:br/></w:r>");
            xml.write("<w:r><w:t xml:space=\"preserve\">");
            writeText(xml, line);
            xml.write("</w:t></w:r>");
            hasText = true;
        }
        xml.write("</w:p>");
    }

    private void openParagraph(boolean pageBreak) throws IOException {
        xml.write(pageBreak ? "<w:p><w:pPr><w:pageBreakBefore/></w:pPr>" : "<w:p>");
    }

    void finish() throws IOException {
        xml.write("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1080\" w:right=\"1080\" w:bottom=\"1080\" w:left=\"1080\" w:header=\"720\" w:footer=\"720\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>");
        xml.flush();
        zip.closeEntry();
        zip.finish();
    }

    static void writeText(BufferedWriter xml, String text) throws IOException {
        for (int offset = 0; offset < text.length();) {
            int ch = text.codePointAt(offset);
            offset += Character.charCount(ch);
            switch (ch) {
                case '&' -> xml.write("&amp;");
                case '<' -> xml.write("&lt;");
                case '>' -> xml.write("&gt;");
                case '\t' -> xml.write("</w:t><w:tab/><w:t xml:space=\"preserve\">");
                default -> {
                    if (ch >= 0x20 && ch <= 0xd7ff || ch >= 0xe000 && ch <= 0xfffd) xml.write(ch);
                    else if (ch >= 0x10000) xml.write(Character.toChars(ch));
                }
            }
        }
    }

    private void part(String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    @Override public void close() throws IOException { zip.close(); }
}
