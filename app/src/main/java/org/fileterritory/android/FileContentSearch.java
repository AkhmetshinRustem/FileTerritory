package org.fileterritory.android;

import android.content.Context;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.util.Arrays;
import java.util.regex.Pattern;

final class FileContentSearch {
    private static final int TEXT_BYTES = 4 * 1024 * 1024;
    private static final int DOCUMENT_BYTES = 24 * 1024 * 1024;
    private static final int TOTAL_BYTES = 192 * 1024 * 1024;
    private static final int MAX_FILES = 1_200;
    private static final int MAX_PAGES = 200;
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");
    private final Context context;
    private final Pattern query;
    private final Runnable check;
    private final boolean privateInput;
    private int remaining = TOTAL_BYTES;
    private int opened;
    private boolean limited;

    interface Input { InputStream open() throws IOException; }

    FileContentSearch(Context context, String needle, Runnable check) {
        this(context, needle, check, false);
    }

    FileContentSearch(Context context, String needle, Runnable check, boolean privateInput) {
        this.context = context;
        String text = compact(needle);
        this.query = Pattern.compile(text.isEmpty() ? "(?!)" : Pattern.quote(text), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        this.check = check;
        this.privateInput = privateInput;
    }

    static boolean supports(String name, String mime) {
        String extension = FileTypes.extension(name);
        return extension.equals("pdf") || "application/pdf".equals(mime) || ConversionFormats.office(extension)
                || FileTypes.text(name, mime) || CodeSyntax.forFile(name) != CodeSyntax.Mode.NONE;
    }

    boolean limited() { return limited; }

    FolderSearch.Content find(String name, String mime, long size, Input source) throws IOException {
        if (!supports(name, mime)) return null;
        String extension = FileTypes.extension(name);
        boolean pdf = extension.equals("pdf") || "application/pdf".equals(mime);
        boolean office = ConversionFormats.office(extension);
        int allowance = Math.min(pdf || office ? DOCUMENT_BYTES : TEXT_BYTES, remaining);
        if (opened == MAX_FILES || allowance == 0 || size > allowance) {
            limited = true;
            return null;
        }
        opened++;
        check.run();
        try (InputStream input = source.open()) {
            if (input == null) throw new IOException("Content source unavailable");
            byte[] bytes = new CancellableInput(input).readNBytes(allowance + 1);
            remaining = Math.max(0, remaining - bytes.length);
            try {
                if (bytes.length > allowance) { limited = true; return null; }
                check.run();
                if (pdf) return pdf(bytes);
                if (office) return findIn(OfficeText.read(new ByteArrayInputStream(bytes), extension), -1);
                return text(bytes);
            } finally { Arrays.fill(bytes, (byte) 0); }
        } catch (android.os.OperationCanceledException stopped) {
            throw stopped;
        } catch (RuntimeException | LinkageError unavailable) {
            throw new IOException(unavailable);
        }
    }

    private FolderSearch.Content pdf(byte[] bytes) throws IOException {
        PDFBoxResourceLoader.init(context.getApplicationContext());
        try (var document = PDDocument.load(new ByteArrayInputStream(bytes),
                privateInput ? ContainerDocumentProvider.pdfMemory()
                        : MemoryUsageSetting.setupTempFileOnly().setTempDir(context.getCacheDir()))) {
            if (!document.getCurrentAccessPermission().canExtractContent()) throw new IOException("PDF text unavailable");
            var text = new StringBuilder();
            var stripper = new PDFTextStripper() {
                @Override protected void endPage(com.tom_roush.pdfbox.pdmodel.PDPage page) throws IOException {
                    super.endPage(page);
                    check.run();
                    var hit = findIn(text.toString(), getCurrentPageNo() - 1);
                    if (hit != null) throw new Found(hit);
                    text.setLength(0);
                }
            };
            stripper.setSortByPosition(true);
            int count = document.getNumberOfPages();
            stripper.setEndPage(Math.min(count, MAX_PAGES));
            try {
                stripper.writeText(document, new java.io.Writer() {
                    @Override public void write(char[] chars, int offset, int length) throws IOException {
                        check.run();
                        if (length > 1_000_000 - text.length()) throw new TextLimit();
                        text.append(chars, offset, length);
                    }
                    @Override public void flush() { }
                    @Override public void close() { }
                });
            } catch (Found found) {
                return found.hit;
            } catch (TextLimit excessive) {
                limited = true;
            }
            if (count > MAX_PAGES) limited = true;
            return null;
        }
    }

    private static final class Found extends IOException {
        final FolderSearch.Content hit;
        Found(FolderSearch.Content hit) { this.hit = hit; }
    }

    private static final class TextLimit extends IOException {}

    private FolderSearch.Content text(byte[] bytes) throws IOException {
        TextEncoding detected = TextEncoding.detect(bytes);
        try { return findIn(detected.decode(bytes), -1); }
        catch (CharacterCodingException invalid) {
            if (detected != TextEncoding.UTF8) throw invalid;
        }
        for (TextEncoding fallback : new TextEncoding[]{TextEncoding.WINDOWS_1251, TextEncoding.WINDOWS_1252,
                TextEncoding.KOI8_R, TextEncoding.CP866, TextEncoding.SHIFT_JIS, TextEncoding.GB18030}) {
            check.run();
            try {
                String decoded = fallback.decode(bytes);
                if (decoded.chars().anyMatch(c -> Character.isISOControl(c) && !Character.isWhitespace(c))) continue;
                var hit = findIn(decoded, -1);
                if (hit != null) return hit;
            } catch (CharacterCodingException invalid) { }
        }
        return null;
    }

    private FolderSearch.Content findIn(String text, int page) {
        return snippet(query, text, page);
    }

    static FolderSearch.Content snippet(Pattern query, String text, int page) {
        String content = compact(text);
        var match = query.matcher(content);
        if (!match.find()) return null;
        int start = Math.max(0, match.start() - 40);
        int end = Math.min(content.length(), Math.min(match.end(), match.start() + 80) + 55);
        if (start > 0 && Character.isLowSurrogate(content.charAt(start))) start--;
        if (end < content.length() && Character.isLowSurrogate(content.charAt(end))) end++;
        return new FolderSearch.Content((start == 0 ? "" : "…") + content.substring(start, end)
                + (end == content.length() ? "" : "…"), page);
    }

    private static String compact(String text) { return SPACE.matcher(text).replaceAll(" ").strip(); }

    private final class CancellableInput extends FilterInputStream {
        CancellableInput(InputStream input) { super(input); }
        @Override public int read() throws IOException { check.run(); return super.read(); }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            check.run();
            return super.read(buffer, offset, Math.min(length, 64 * 1024));
        }
    }
}
