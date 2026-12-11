package org.fileterritory.android;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;
import org.apache.poi.hslf.record.SlideListWithText;
import org.apache.poi.hslf.record.TextBytesAtom;
import org.apache.poi.hslf.record.TextCharsAtom;
import org.apache.poi.hslf.usermodel.HSLFSlideShowImpl;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlPullParserFactory;

final class OfficeText {
    private static final int INPUT_LIMIT = 24 * 1024 * 1024;
    private static final int TEXT_LIMIT = 1_000_000;
    private static final String DRAWING = "http://schemas.openxmlformats.org/drawingml/2006/main";
    private static final String WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String ODF = "urn:oasis:names:tc:opendocument:xmlns:";
    private static final String DUBLIN_CORE = "http://purl.org/dc/elements/1.1/";
    private static final int METADATA_LIMIT = 64 * 1024;
    private static final java.util.regex.Pattern XML_ENCODING = java.util.regex.Pattern.compile(
            "^\\s*<\\?xml\\s+[^?]*?\\bencoding\\s*=\\s*(['\"])([A-Za-z0-9_.-]{1,40})\\1",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    record Preview(String text, String title, String author) {}

    static Preview preview(InputStream source, String extension) throws IOException {
        String[] metadata = new String[2];
        String text = read(source, extension, metadata);
        return new Preview(text, metadata[0], metadata[1]);
    }

    static String read(InputStream source, String extension) throws IOException { return read(source, extension, null); }

    private static String read(InputStream source, String extension, String[] metadata) throws IOException {
        byte[] bytes = source.readNBytes(INPUT_LIMIT + 1);
        if (bytes.length > INPUT_LIMIT) throw new IOException("Document limit");
        try {
            String result = switch (extension) {
                case "doc" -> word(bytes);
                case "ppt" -> slides(bytes);
                case "xls" -> workbook(bytes);
                case "rtf" -> RtfText.read(bytes, TEXT_LIMIT);
                case "fb2" -> paragraphs(bytes, "fb2");
                case "docx", "pptx", "xlsx", "odt", "ods", "odp" -> packageText(bytes, extension, metadata);
                default -> throw new IOException("Unsupported document");
            };
            if (result.length() > TEXT_LIMIT) throw new IOException("Document text limit");
            return result.strip();
        } catch (XmlPullParserException | RuntimeException failure) {
            throw new IOException("Cannot read document text", failure);
        } finally { java.util.Arrays.fill(bytes, (byte) 0); }
    }

    private static String word(byte[] bytes) throws IOException {
        try (var word = new WordExtractor(new ByteArrayInputStream(bytes))) { return word.getText(); }
    }

    private static String workbook(byte[] bytes) throws IOException {
        var output = new StringBuilder();
        var formatter = new DataFormatter(java.util.Locale.ROOT);
        try (var book = new HSSFWorkbook(new ByteArrayInputStream(bytes))) {
            for (var sheet : book) {
                append(output, "\n" + sheet.getSheetName() + "\n\n");
                for (var row : sheet) {
                    int column = 0;
                    for (Cell cell : row) {
                        for (; column < cell.getColumnIndex(); column++) append(output, "\t");
                        String value = cell.getCellType() == CellType.FORMULA ? cached(cell) : formatter.formatCellValue(cell);
                        append(output, value);
                    }
                    append(output, "\n");
                }
            }
        }
        return output.toString();
    }

    private static String cached(Cell cell) {
        return switch (cell.getCachedFormulaResultType()) {
            case NUMERIC -> Double.toString(cell.getNumericCellValue());
            case STRING -> cell.getStringCellValue();
            case BOOLEAN -> Boolean.toString(cell.getBooleanCellValue());
            default -> "";
        };
    }

    private static String slides(byte[] bytes) throws IOException {
        StringBuilder output = new StringBuilder();
        try (var show = new HSLFSlideShowImpl(new ByteArrayInputStream(bytes))) {
            for (var record : show.getRecords()) {
                if (!(record instanceof org.apache.poi.hslf.record.Slide slide) || slide.getPPDrawing() == null) continue;
                append(output, "\n");
                for (var wrapper : slide.getPPDrawing().getTextboxWrappers()) appendPptRecords(output, wrapper.getChildRecords());
            }
            if (!output.toString().isBlank()) return output.toString();
            for (var record : show.getRecords()) {
                if (!(record instanceof org.apache.poi.hslf.record.Document document)) continue;
                var slideList = document.getSlideSlideListWithText();
                if (slideList == null) continue;
                for (SlideListWithText.SlideAtomsSet slide : slideList.getSlideAtomsSets()) {
                    append(output, "\n");
                    appendPptRecords(output, slide.getSlideRecords());
                }
            }
        }
        return output.toString();
    }

    private static void appendPptRecords(StringBuilder output, org.apache.poi.hslf.record.Record[] records) throws IOException {
        for (var member : records) {
            if (member instanceof TextCharsAtom chars) append(output, chars.getText() + "\n");
            else if (member instanceof TextBytesAtom ansi) append(output, ansi.getText() + "\n");
        }
    }

    private static String packageText(byte[] source, String type, String[] metadata) throws IOException, XmlPullParserException {
        Map<String, byte[]> parts = new HashMap<>();
        int bytes = 0, count = 0;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(source))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (++count > 2500) throw new IOException("Document entry limit");
                String name = entry.getName();
                boolean wanted = switch (type) {
                    case "docx" -> name.equals("word/document.xml");
                    case "pptx" -> name.matches("ppt/slides/slide[0-9]{1,4}\\.xml");
                    case "xlsx" -> name.matches("xl/worksheets/sheet[0-9]{1,4}\\.xml")
                            || name.equals("xl/sharedStrings.xml") || name.equals("xl/workbook.xml");
                    default -> name.equals("content.xml");
                };
                int free = INPUT_LIMIT - bytes;
                // Bound decompression even for ignored parts, as ZipInputStream drains them.
                if (wanted) {
                    byte[] data = zip.readNBytes(free + 1);
                    bytes += data.length;
                    if (bytes > INPUT_LIMIT || parts.putIfAbsent(name, data) != null) throw new IOException("Invalid document parts");
                } else if (metadata != null && name.equals(type.startsWith("od") ? "meta.xml" : "docProps/core.xml")) {
                    byte[] data = zip.readNBytes(Math.min(free, METADATA_LIMIT) + 1);
                    try {
                        bytes += data.length;
                        if (data.length <= METADATA_LIMIT) readMetadata(data, metadata);
                        else if (bytes <= INPUT_LIMIT) bytes += (int) zip.skip((long) INPUT_LIMIT - bytes + 1);
                        if (bytes > INPUT_LIMIT) throw new IOException("Document expansion limit");
                    } finally { java.util.Arrays.fill(data, (byte) 0); }
                } else {
                    bytes += (int) zip.skip((long) free + 1);
                    if (bytes > INPUT_LIMIT) throw new IOException("Document expansion limit");
                }
            }
        }
        if (parts.isEmpty()) throw new IOException("Missing document XML");
        if (type.equals("xlsx")) return spreadsheet(parts);
        var result = new StringBuilder();
        for (var part : parts.entrySet().stream().sorted(Comparator.comparingInt(entry -> number(entry.getKey()))).toList()) {
            append(result, paragraphs(part.getValue(), type));
            append(result, "\n\n");
        }
        return result.toString();
    }

    private static void readMetadata(byte[] data, String[] metadata) {
        try {
            var xml = parser(data);
            for (int event = xml.getEventType(); event != XmlPullParser.END_DOCUMENT; event = xml.next()) {
                if (event != XmlPullParser.START_TAG || !DUBLIN_CORE.equals(xml.getNamespace())) continue;
                int index = switch (xml.getName()) {
                    case "title" -> 0;
                    case "creator" -> 1;
                    default -> -1;
                };
                if (index < 0 || metadata[index] != null) continue;
                String value = xml.nextText().strip();
                if (!value.isEmpty() && value.length() <= 2048) metadata[index] = value;
            }
        } catch (IOException | XmlPullParserException | RuntimeException ignored) { /* Optional metadata. */ }
    }

    private static XmlPullParser parser(byte[] data) throws XmlPullParserException {
        var factory = XmlPullParserFactory.newInstance();
        factory.setNamespaceAware(true);
        XmlPullParser parser = factory.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        String prefix = new String(data, 0, Math.min(data.length, 512), java.nio.charset.StandardCharsets.ISO_8859_1);
        var declared = XML_ENCODING.matcher(prefix);
        parser.setInput(new ByteArrayInputStream(data), declared.find() ? declared.group(2) : null);
        return parser;
    }

    private static String paragraphs(byte[] data, String type) throws XmlPullParserException, IOException {
        var parser = parser(data);
        var output = new StringBuilder();
        int block = 0, fb2Body = 0;
        boolean direct = type.startsWith("od") || type.equals("fb2");
        for (int event = parser.nextToken(); event != XmlPullParser.END_DOCUMENT; event = parser.nextToken()) {
            if (event == XmlPullParser.DOCDECL) throw new IOException("Document type declarations are unsupported");
            String tag = parser.getName();
            if (event == XmlPullParser.START_TAG || event == XmlPullParser.END_TAG) {
                var ns = parser.getNamespace();
                if (type.equals("fb2") && tag.equals("body")) fb2Body = event == XmlPullParser.START_TAG ? parser.getDepth() : 0;
                if (event == XmlPullParser.START_TAG) {
                    boolean text = type.equals("docx") && WORD.equals(ns) && tag.equals("t")
                            || type.equals("pptx") && DRAWING.equals(ns) && tag.equals("t")
                            || type.startsWith("od") && (ODF + "text:1.0").equals(ns) && (tag.equals("p") || tag.equals("h"))
                            || type.equals("fb2") && fb2Body > 0 && (tag.equals("p") || tag.equals("v"));
                    if (text && block == 0) block = parser.getDepth();
                    if (WORD.equals(ns) && (tag.equals("tab") || tag.equals("br"))) append(output, tag.equals("tab") ? "\t" : "\n");
                } else {
                    if (parser.getDepth() == block) {
                        block = 0;
                        if (direct) append(output, "\n");
                    }
                    if ((WORD.equals(ns) || DRAWING.equals(ns)) && tag.equals("p")) append(output, "\n");
                }
            } else if (block > 0 && (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT || event == XmlPullParser.ENTITY_REF)) {
                String text = parser.getText();
                if (text != null) append(output, text);
            }
        }
        return output.toString();
    }

    private static String spreadsheet(Map<String, byte[]> parts) throws IOException, XmlPullParserException {
        var output = new StringBuilder();
        var shared = attributes(parts.get("xl/sharedStrings.xml"), "si", null);
        var sheets = attributes(parts.get("xl/workbook.xml"), "sheet", "name");
        for (var part : parts.entrySet().stream().filter(entry -> entry.getKey().startsWith("xl/worksheets/"))
                .sorted(Comparator.comparingInt(entry -> number(entry.getKey()))).toList()) {
            int sheet = number(part.getKey()) - 1;
            if (sheet >= 0 && sheet < sheets.size()) append(output, "\n" + sheets.get(sheet) + "\n\n");
            var parser = parser(part.getValue());
            int previous = -1;
            String type = null;
            for (int event = parser.nextTag(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                String tag = parser.getName();
                if (event == XmlPullParser.DOCDECL) throw new IOException("Unsupported sheet declaration");
                if (event == XmlPullParser.START_TAG && tag.equals("c")) {
                    type = parser.getAttributeValue(null, "t");
                    int column = column(parser.getAttributeValue(null, "r"), previous + 1);
                    for (int next = previous; next < column - 1; next++) append(output, "\t");
                    if (previous >= 0) append(output, "\t");
                    previous = column;
                } else if (event == XmlPullParser.START_TAG && (tag.equals("v") || tag.equals("t"))) {
                    String value = parser.nextText();
                    if ("s".equals(type)) {
                        try { value = shared.get(Integer.parseInt(value)); }
                        catch (IndexOutOfBoundsException | NumberFormatException invalid) { throw new IOException("Invalid shared string", invalid); }
                    }
                    append(output, value);
                } else if (event == XmlPullParser.END_TAG && tag.equals("row")) { append(output, "\n"); previous = -1; }
            }
        }
        return output.toString();
    }

    private static List<String> attributes(byte[] data, String name, String attribute) throws XmlPullParserException, IOException {
        var values = new ArrayList<String>();
        if (data == null) return values;
        var parser = parser(data);
        StringBuilder current = null;
        int total = 0;
        for (int event = parser.nextToken(); event != XmlPullParser.END_DOCUMENT; event = parser.nextToken()) {
            if (event == XmlPullParser.DOCDECL) throw new IOException("Unsupported sheet declaration");
            String tag = parser.getName();
            if (event == XmlPullParser.START_TAG && name.equals(tag)) {
                current = new StringBuilder();
                if (attribute != null) current.append(java.util.Objects.toString(parser.getAttributeValue(null, attribute), ""));
            } else if (event == XmlPullParser.START_TAG && current != null && attribute == null && tag.equals("t")) {
                append(current, parser.nextText());
            } else if (event == XmlPullParser.END_TAG && current != null && name.equals(tag)) {
                total += current.length();
                if (total > TEXT_LIMIT || values.size() >= 100_000) throw new IOException("Spreadsheet text limit");
                values.add(current.toString());
                current = null;
            }
        }
        return values;
    }

    private static int column(String address, int fallback) throws IOException {
        if (address == null) return fallback;
        int column = 0;
        for (int i = 0; i < address.length(); i++) {
            char ch = address.charAt(i);
            if (ch < 'A' || ch > 'Z') break;
            column = column * 26 + ch - 'A' + 1;
            if (column > 256) throw new IOException("Spreadsheet column limit");
        }
        return Math.max(0, column - 1);
    }

    private static int number(String name) {
        int result = 0;
        for (int i = name.lastIndexOf('/') + 1; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch >= '0' && ch <= '9') result = result * 10 + ch - '0';
        }
        return result;
    }

    private static void append(StringBuilder destination, String value) throws IOException {
        if (value.length() > TEXT_LIMIT - destination.length() || Thread.currentThread().isInterrupted()) throw new IOException("Document text limit");
        destination.append(value);
    }

    private OfficeText() {}
}
