package org.fileterritory.android;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Writes editable Word paragraphs and tables at page coordinates. */
final class LayoutDocxWriter implements AutoCloseable {
    private static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private final java.io.ByteArrayOutputStream document = new java.io.ByteArrayOutputStream();
    private final ZipOutputStream zip;
    private final BufferedWriter xml;
    private int media;
    private double xScale, yScale;
    private int pageWidth, pageHeight;

    record Text(String value, OcrPageLayout.Box box, int size, int widthPercent, String color, boolean bold) {}

    interface Image { void write(OutputStream output) throws IOException; }
    record Picture(OcrPageLayout.Box box, Image image) {}

    LayoutDocxWriter(OutputStream output) {
        zip = new ZipOutputStream(output, StandardCharsets.UTF_8);
        xml = new BufferedWriter(new java.io.OutputStreamWriter(new OutputStream() {
            @Override public void write(int value) throws IOException {
                if (document.size() >= 16 * 1024 * 1024) throw new IOException("OCR layout limit");
                document.write(value);
            }
            @Override public void write(byte[] data, int offset, int count) throws IOException {
                if (count > 16 * 1024 * 1024 - document.size()) throw new IOException("OCR layout limit");
                document.write(data, offset, count);
            }
        }, StandardCharsets.UTF_8));
    }

    void start() throws IOException {
        xml.write("""
                <?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                 xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                 xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><w:body>
                """);
    }

    void page(int pointsWide, int pointsHigh, int rasterWidth, int rasterHeight, List<Text> lines,
            List<OcrTables.FilledTable> tables, List<Picture> pictures, boolean last) throws IOException {
        double scale = Math.min(20.0, 31680.0 / Math.max(pointsWide, pointsHigh));
        pageWidth = Math.max(1, (int) Math.round(pointsWide * scale));
        pageHeight = Math.max(1, (int) Math.round(pointsHigh * scale));
        xScale = pageWidth / (double) rasterWidth;
        yScale = pageHeight / (double) rasterHeight;
        xml.write("<w:p><w:pPr><w:spacing w:before=\"0\" w:after=\"0\" w:line=\"20\" w:lineRule=\"exact\"/></w:pPr>");
        for (var picture : pictures) picture(picture);
        xml.write("</w:p>");
        for (var line : lines) paragraph(line);
        if (!lines.isEmpty()) emptyParagraph();
        for (var table : tables) {
            table(table);
            emptyParagraph();
        }
        if (last) {
            section();
        } else {
            xml.write("<w:p><w:pPr><w:spacing w:before=\"0\" w:after=\"0\" w:line=\"20\" w:lineRule=\"exact\"/>");
            section();
            xml.write("</w:pPr></w:p>");
        }
    }

    private void emptyParagraph() throws IOException {
        xml.write("<w:p><w:pPr><w:spacing w:before=\"0\" w:after=\"0\" w:line=\"20\" w:lineRule=\"exact\"/></w:pPr></w:p>");
    }

    private void section() throws IOException {
        xml.write("<w:sectPr><w:type w:val=\"nextPage\"/><w:pgSz w:w=\"" + pageWidth + "\" w:h=\"" + pageHeight
                + "\"" + (pageWidth > pageHeight ? " w:orient=\"landscape\"" : "")
                + "/><w:pgMar w:top=\"0\" w:right=\"0\" w:bottom=\"0\" w:left=\"0\""
                + " w:header=\"0\" w:footer=\"0\" w:gutter=\"0\"/></w:sectPr>");
    }

    private void paragraph(Text line) throws IOException {
        var box = line.box();
        int left = x(box.left());
        int top = Math.max(0, y(box.top()) - 2 * line.size());
        int width = Math.max(1, Math.min(pageWidth - left, x(box.right()) - left + 120));
        xml.write("<w:p><w:pPr><w:framePr w:w=\"" + width + "\" w:hAnchor=\"page\" w:vAnchor=\"page\""
                + " w:x=\"" + left + "\" w:y=\"" + top + "\" w:wrap=\"none\"/>"
                + "<w:spacing w:before=\"0\" w:after=\"0\" w:line=\"" + Math.max(20, line.size() * 12)
                + "\" w:lineRule=\"atLeast\"/></w:pPr>");
        text(line.value(), line.size(), line.widthPercent(), line.color(), line.bold());
        xml.write("</w:p>");
    }

    private void text(String value, int size, int width, String color, boolean bold) throws IOException {
        String[] parts = value.split("\\R", -1);
        xml.write("<w:r><w:rPr><w:rFonts w:ascii=\"Arial\" w:hAnsi=\"Arial\" w:cs=\"Arial\"/>");
        if (bold) xml.write("<w:b/>");
        xml.write("<w:color w:val=\"" + color + "\"/><w:w w:val=\"" + width + "\"/><w:sz w:val=\""
                + size + "\"/><w:szCs w:val=\"" + size + "\"/></w:rPr>");
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) xml.write("<w:br/>");
            xml.write("<w:t xml:space=\"preserve\">");
            DocxWriter.writeText(xml, parts[i]);
            xml.write("</w:t>");
        }
        xml.write("</w:r>");
    }

    private void table(OcrTables.FilledTable table) throws IOException {
        var columns = table.geometry().columns();
        var rows = table.geometry().rows();
        int left = x(columns[0]), top = y(rows[0]);
        int width = Math.max(1, x(columns[columns.length - 1]) - left);
        xml.write("<w:tbl><w:tblPr><w:tblpPr w:horzAnchor=\"page\" w:vertAnchor=\"page\" w:tblpX=\"" + left
                + "\" w:tblpY=\"" + top + "\" w:leftFromText=\"0\" w:rightFromText=\"0\" w:topFromText=\"0\" w:bottomFromText=\"0\"/>"
                + "<w:tblW w:w=\"" + width + "\" w:type=\"dxa\"/><w:tblBorders>");
        for (var edge : List.of("top", "left", "bottom", "right", "insideH", "insideV")) {
            xml.write("<w:" + edge + " w:val=\"single\" w:sz=\"4\" w:color=\"000000\"/>");
        }
        xml.write("</w:tblBorders><w:tblLayout w:type=\"fixed\"/><w:tblCellMar><w:top w:w=\"10\" w:type=\"dxa\"/>"
                + "<w:left w:w=\"50\" w:type=\"dxa\"/><w:bottom w:w=\"10\" w:type=\"dxa\"/><w:right w:w=\"40\" w:type=\"dxa\"/>"
                + "</w:tblCellMar></w:tblPr><w:tblGrid>");
        for (int c = 1; c < columns.length; c++) xml.write("<w:gridCol w:w=\"" + (x(columns[c]) - x(columns[c - 1])) + "\"/>");
        xml.write("</w:tblGrid>");
        for (int r = 0; r < table.cells().size(); r++) {
            int height = Math.max(20, y(rows[r + 1]) - y(rows[r]));
            xml.write("<w:tr><w:trPr><w:cantSplit/><w:trHeight w:val=\"" + height + "\" w:hRule=\"atLeast\"/></w:trPr>");
            for (var cell : table.cells().get(r)) {
                int cellWidth = x(columns[cell.column() + cell.span()]) - x(columns[cell.column()]);
                xml.write("<w:tc><w:tcPr><w:tcW w:w=\"" + cellWidth + "\" w:type=\"dxa\"/>");
                if (cell.span() > 1) xml.write("<w:gridSpan w:val=\"" + cell.span() + "\"/>");
                if (cell.merge() == OcrTables.Merge.START) xml.write("<w:vMerge w:val=\"restart\"/>");
                if (cell.merge() == OcrTables.Merge.CONTINUE) xml.write("<w:vMerge/>");
                xml.write("<w:vAlign w:val=\"center\"/></w:tcPr><w:p><w:pPr><w:spacing w:before=\"0\" w:after=\"0\"/></w:pPr>");
                text(cell.text(), Math.min(28, Math.max(10, height / 15)), 100, "000000", false);
                xml.write("</w:p></w:tc>");
            }
            xml.write("</w:tr>");
        }
        xml.write("</w:tbl>");
    }

    private void picture(Picture picture) throws IOException {
        int id = ++media;
        zip.putNextEntry(new ZipEntry("word/media/image" + id + ".png"));
        picture.image().write(zip);
        zip.closeEntry();
        var box = picture.box();
        long left = x(box.left()) * 635L, top = y(box.top()) * 635L;
        String size = " cx=\"" + Math.max(1, x(box.width())) * 635L + "\" cy=\"" + Math.max(1, y(box.height())) * 635L + "\"";
        String name = " name=\"Image " + id + "\"";
        xml.write("<w:r><w:drawing><wp:anchor distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\" simplePos=\"0\""
                + " relativeHeight=\"" + id + "\" behindDoc=\"1\" locked=\"0\" layoutInCell=\"1\" allowOverlap=\"1\">"
                + "<wp:simplePos x=\"0\" y=\"0\"/><wp:positionH relativeFrom=\"page\"><wp:posOffset>" + left + "</wp:posOffset></wp:positionH>"
                + "<wp:positionV relativeFrom=\"page\"><wp:posOffset>" + top + "</wp:posOffset></wp:positionV>"
                + "<wp:extent" + size + "/><wp:wrapNone/><wp:docPr id=\"" + id + "\"" + name + "/>"
                + "<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">"
                + "<pic:pic><pic:nvPicPr><pic:cNvPr id=\"0\"" + name + "/><pic:cNvPicPr/></pic:nvPicPr>"
                + "<pic:blipFill><a:blip r:embed=\"image" + id + "\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>"
                + "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext" + size + "/></a:xfrm>"
                + "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:anchor></w:drawing></w:r>");
    }

    private int x(int pixels) { return (int) Math.round(xScale * pixels); }
    private int y(int pixels) { return (int) Math.round(yScale * pixels); }

    void finish() throws IOException {
        xml.write("</w:body></w:document>");
        xml.close();
        part("[Content_Types].xml", """
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="png" ContentType="image/png"/>
                  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                  <Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>
                </Types>
                """);
        String begin = "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">";
        part("_rels/.rels", begin + relationship("rId1", "officeDocument", "word/document.xml") + "</Relationships>");
        var relationships = new StringBuilder(begin).append(relationship("settings", "settings", "settings.xml"));
        for (int i = 1; i <= media; i++) relationships.append(relationship("image" + i, "image", "media/image" + i + ".png"));
        part("word/_rels/document.xml.rels", relationships.append("</Relationships>").toString());
        part("word/settings.xml", "<w:settings xmlns:w=\"" + WORD + "\"><w:doNotAutoCompressPictures/></w:settings>");
        zip.putNextEntry(new ZipEntry("word/document.xml"));
        document.writeTo(zip);
        zip.closeEntry();
        zip.finish();
    }

    private static String relationship(String id, String type, String target) {
        return "<Relationship Id=\"" + id + "\" Type=\"" + REL + "/" + type + "\" Target=\"" + target + "\"/>";
    }

    private void part(String name, String value) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(value.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    @Override public void close() throws IOException {
        try (var documentXml = xml; var archive = zip) {
            // Each resource closes independently if a conversion stops partway.
        } finally {
            document.reset();
        }
    }
}
