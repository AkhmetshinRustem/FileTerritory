package org.fileterritory.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import java.util.Locale;
import android.net.Uri;
import java.util.ArrayList;
import java.util.List;
import java.nio.charset.StandardCharsets;
import android.graphics.pdf.PdfRenderer;
import com.googlecode.tesseract.android.TessBaseAPI;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

final class PdfOcr {
    static final int PAGE_LIMIT = 300;
    private static final int TEXT_LIMIT = 250_000;
    private static final int DPI = 300;
    static final int DOCX_DPI = 360;
    private static final int EDGE_LIMIT = 4096;
    private static final long PIXEL_LIMIT = 12_000_000;
    private static final int DOCX_EDGE_LIMIT = 5200;
    private static final long DOCX_PIXEL_LIMIT = 16_000_000;

    enum Language {
        ENGLISH("English", "eng", 15_400_601), RUSSIAN("Русский + English", "rus", 15_301_764);
        final String label, id;
        final long size;
        Language(String label, String id, long size) { this.label = label; this.id = id; this.size = size; }
    }

    static final class NoText extends IOException {}

    enum ScanMode { AUTO, FADED, SPARSE }
    record Settings(Language language, boolean forceOcr, int dpi, ScanMode scanMode) {
        Settings(Language language, boolean forceOcr, int dpi) { this(language, forceOcr, dpi, ScanMode.AUTO); }
    }
    private record Recognition(String text, int confidence, List<OcrTables.Word> words) {}

    static void convert(Context context, Uri source, PdfRenderer renderer, OutputStream output, Settings settings,
            BooleanSupplier cancelled, IntConsumer completed) throws IOException {
        int count = renderer.getPageCount();
        checkCount(count);
        try (var docx = new LayoutDocxWriter(context.getCacheDir().toPath(), output);
                var session = new Session(context, settings.language());
                var pdf = openPictureSource(context, source)) {
            docx.start();
            long textSize = 0;
            for (int index = 0; index < count; index++) {
                RemoteStorage.checkCancelled(cancelled);
                try (var page = renderer.openPage(index)) {
                    Bitmap bitmap = render(page, settings.dpi(), true);
                    try {
                        var sample = sample(bitmap);
                        var extractedPictures = pictureBoxes(pdf, index, sample);
                        var pictures = extractedPictures;
                        var nativeWords = settings.forceOcr() ? List.<OcrTables.Word>of() : nativeWords(page, sample);
                        var words = nativeWords;
                        if (words.isEmpty()) {
                            var result = recognize(bitmap, session.get(), Math.round(bitmap.getWidth() * 72f / page.getWidth()),
                                    true, settings.scanMode(), cancelled);
                            words = result.words().stream().filter(word -> extractedPictures.stream().noneMatch(
                                    picture -> picture.contains(word.x(), word.y()))).toList();
                        } else {
                            // A picture crop must never duplicate the editable text drawn across it in the source.
                            pictures = extractedPictures.stream().filter(box -> nativeWords.stream()
                                    .noneMatch(word -> box.overlaps(OcrPageLayout.box(word)))).toList();
                        }
                        for (var word : words) textSize += word.text().length();
                        if (textSize > 8_000_000) throw new IOException("OCR document text limit");
                        writePage(docx, bitmap, page.getWidth(), page.getHeight(), sample, words, pictures, index + 1 == count);
                    } finally { bitmap.recycle(); }
                }
                completed.accept(index + 1);
            }
            RemoteStorage.checkCancelled(cancelled);
            docx.finish();
        }
    }

    static void image(Context context, Uri source, String extension, OutputStream output, boolean docx, Settings settings,
            BooleanSupplier cancelled) throws IOException {
        RemoteStorage.checkCancelled(cancelled);
        Bitmap decoded;
        try { decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(), source),
                (decoder, info, imageSource) -> {
                    var size = info.getSize();
                    float scale = Math.min(1, renderScale(size.getWidth(), size.getHeight(), 1));
                    decoder.setTargetSize(Math.max(1, Math.round(size.getWidth() * scale)),
                            Math.max(1, Math.round(size.getHeight() * scale)));
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                }); }
        catch (IOException unsupported) { decoded = FileConverter.decodeScan(context, source, extension, cancelled); }
        Bitmap bitmap = decoded;
        try (var session = new Session(context, settings.language())) {
            if (decoded.hasAlpha()) {
                bitmap = Bitmap.createBitmap(decoded.getWidth(), decoded.getHeight(), Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(Color.WHITE);
                new Canvas(bitmap).drawBitmap(decoded, 0, 0, null);
                decoded.recycle();
            }
            var result = recognize(bitmap, session.get(), settings.dpi(), docx, settings.scanMode(), cancelled);
            if (result.text().isBlank()) throw new NoText();
            RemoteStorage.checkCancelled(cancelled);
            if (docx) {
                try (var document = new LayoutDocxWriter(context.getCacheDir().toPath(), output)) {
                    double scale = 842.0 / Math.max(bitmap.getWidth(), bitmap.getHeight());
                    document.start();
                    writePage(document, bitmap, Math.max(1, (int) Math.round(bitmap.getWidth() * scale)),
                            Math.max(1, (int) Math.round(bitmap.getHeight() * scale)), sample(bitmap),
                            result.words(), List.of(), true);
                    document.finish();
                }
            } else {
                output.write(result.text().getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            bitmap.recycle();
            if (!decoded.isRecycled()) decoded.recycle();
        }
    }

    private record Sample(int width, int height, int[] pixels) {}

    private static int sampleWidth(Bitmap bitmap) {
        return Math.max(1, Math.round(bitmap.getWidth() * sampleScale(bitmap)));
    }

    private static int sampleHeight(Bitmap bitmap) {
        return Math.max(1, Math.round(bitmap.getHeight() * sampleScale(bitmap)));
    }

    private static float sampleScale(Bitmap bitmap) { return Math.min(1, 1250f / Math.max(bitmap.getWidth(), bitmap.getHeight())); }

    private static Sample sample(Bitmap bitmap) {
        int width = sampleWidth(bitmap), height = sampleHeight(bitmap);
        Bitmap scaled = Bitmap.createScaledBitmap(bitmap, width, height, true);
        try {
            int[] pixels = new int[width * height];
            scaled.getPixels(pixels, 0, width, 0, 0, width, height);
            return new Sample(width, height, pixels);
        } finally { if (scaled != bitmap) scaled.recycle(); }
    }

    private static PDDocument openPictureSource(Context context, Uri source) {
        PDFBoxResourceLoader.init(context.getApplicationContext());
        try (var input = context.getContentResolver().openInputStream(source)) {
            return input == null ? null : PDDocument.load(input, ContainerDocumentProvider.isContainer(source)
                    ? ContainerDocumentProvider.pdfMemory()
                    : MemoryUsageSetting.setupTempFileOnly().setTempDir(context.getCacheDir()));
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private static List<OcrPageLayout.Box> pictureBoxes(PDDocument document, int page, Sample sample) {
        if (document == null || page >= document.getNumberOfPages()) return List.of();
        try {
            return PdfImageBounds.read(document.getPage(page), sample.width(), sample.height());
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            return List.of();
        }
    }

    private static void writePage(LayoutDocxWriter writer, Bitmap bitmap, int pointsWide, int pointsHigh,
            Sample sample, List<OcrTables.Word> words, List<OcrPageLayout.Box> pdfImages, boolean last) throws IOException {
        var tables = OcrTables.detect(sample.pixels(), sample.width(), sample.height()).stream().filter(
                table -> pdfImages.stream().noneMatch(OcrPageLayout.box(table)::overlaps)).toList();
        var content = OcrTables.fill(words, tables);
        var exclusions = new ArrayList<>(pdfImages);
        for (var table : content.tables()) exclusions.add(OcrPageLayout.box(table.geometry()));
        var figures = new ArrayList<>(pdfImages);
        figures.addAll(OcrPageLayout.figures(sample.pixels(), sample.width(), sample.height(), words, exclusions));
        var pictures = new ArrayList<LayoutDocxWriter.Picture>();
        for (var box : figures) pictures.add(new LayoutDocxWriter.Picture(box, stream -> crop(bitmap, sample, box, stream)));
        var paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        var bounds = new Rect();
        double xScale = pointsWide / (double) sample.width(), yScale = pointsHigh / (double) sample.height();
        var lines = new ArrayList<LayoutDocxWriter.Text>();
        for (var line : OcrPageLayout.lines(content.words())) {
            paint.setTextSize(40);
            paint.getTextBounds(line.text(), 0, line.text().length(), bounds);
            int size = Math.max(10, Math.min(220, (int) Math.round(80 * line.glyphHeight() * yScale / Math.max(18, bounds.height()))));
            paint.setTextSize(size / 2f);
            int width = Math.max(40, Math.min(200, (int) Math.round(100 * xScale * line.bounds().width()
                    / Math.max(1, paint.measureText(line.text())))));
            lines.add(new LayoutDocxWriter.Text(line.text(), line.bounds(), size, width, ink(sample, line.bounds()),
                    size >= 32 && line.text().length() < 100));
        }
        writer.page(pointsWide, pointsHigh, sample.width(), sample.height(), lines, content.tables(), pictures, last);
    }

    private static String ink(Sample sample, OcrPageLayout.Box box) {
        int red = 0, green = 0, blue = 0, count = 0;
        for (int y = box.top(); y < box.bottom(); y++) {
            for (int x = box.left(); x < box.right(); x++) {
                int rgb = sample.pixels()[y * sample.width() + x];
                int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
                if (r + g + b < 420) { red += r; green += g; blue += b; count++; }
            }
        }
        return count == 0 ? "000000" : String.format(Locale.ROOT, "%02X%02X%02X", red / count, green / count, blue / count);
    }

    private static void crop(Bitmap bitmap, Sample sample, OcrPageLayout.Box box, OutputStream output) throws IOException {
        double x = bitmap.getWidth() / (double) sample.width(), y = bitmap.getHeight() / (double) sample.height();
        int left = (int) Math.floor(box.left() * x), top = (int) Math.floor(box.top() * y);
        int right = Math.min(bitmap.getWidth(), (int) Math.ceil(box.right() * x));
        int bottom = Math.min(bitmap.getHeight(), (int) Math.ceil(box.bottom() * y));
        Bitmap picture = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top);
        try {
            if (!picture.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("Could not encode illustration");
        } finally { if (picture != bitmap) picture.recycle(); }
    }

    private static List<OcrTables.Word> nativeWords(PdfRenderer.Page page, Sample sample) {
        if (android.os.Build.VERSION.SDK_INT < 35) return List.of();
        var words = new ArrayList<OcrTables.Word>();
        int line = 0;
        for (var block : page.getTextContents()) {
            String value = block.getText();
            if (value == null || value.isBlank()) continue;
            var bounds = block.getBounds();
            if (bounds == null || bounds.isEmpty()) return List.of();
            String[] rows = value.strip().split("\\R");
            if (rows.length > 1 && rows.length != bounds.size()) return List.of();
            if (rows.length == 1) {
                var union = new android.graphics.RectF(bounds.get(0));
                for (var area : bounds) {
                    if (Math.abs(union.centerY() - area.centerY()) > Math.max(union.height(), area.height()) * .45f) return List.of();
                    union.union(area);
                }
                nativeLine(words, rows[0], union, line++, page, sample);
            } else {
                for (int i = 0; i < rows.length; i++) nativeLine(words, rows[i], bounds.get(i), line++, page, sample);
            }
            if (words.size() > 40_000) return List.of();
        }
        return words;
    }

    private static void nativeLine(List<OcrTables.Word> words, String text, android.graphics.RectF area,
            int line, PdfRenderer.Page page, Sample sample) {
        if (text.isBlank()) return;
        float xScale = sample.width() / (float) page.getWidth(), yScale = sample.height() / (float) page.getHeight();
        int top = Math.max(0, (int) (area.top * yScale));
        int bottom = Math.min(sample.height(), (int) Math.ceil(area.bottom * yScale));
        int left = Math.max(0, (int) (area.left * xScale));
        int right = Math.min(sample.width(), (int) Math.ceil(area.right * xScale));
        if (left >= right || top >= bottom) return;
        var matcher = java.util.regex.Pattern.compile("\\S+").matcher(text);
        while (matcher.find()) {
            int start = left + (right - left) * matcher.start() / text.length();
            int end = Math.max(start + 1, left + (right - left) * matcher.end() / text.length());
            words.add(new OcrTables.Word(matcher.group(), start, top, end, bottom, line));
        }
    }

    interface PageText { void write(String text) throws IOException; }

    static void process(Context context, PdfRenderer renderer, Settings settings,
            BooleanSupplier cancelled, IntConsumer completed, PageText result) throws IOException {
        int count = renderer.getPageCount();
        checkCount(count);
        boolean recognized = false;
        try (var session = new Session(context, settings.language())) {
            for (int index = 0; index < count; index++) {
                RemoteStorage.checkCancelled(cancelled);
                try (var page = renderer.openPage(index)) {
                    String text = settings.forceOcr() ? "" : textLayer(page);
                    if (text.isBlank()) {
                        Bitmap bitmap = render(page, settings.dpi(), false);
                        try {
                            text = recognize(bitmap, session.get(), Math.round(bitmap.getWidth() * 72f / page.getWidth()),
                                    false, settings.scanMode(), cancelled).text();
                        } finally { bitmap.recycle(); }
                    }
                    RemoteStorage.checkCancelled(cancelled);
                    result.write(text);
                    recognized |= !text.isBlank();
                }
                completed.accept(index + 1);
            }
            if (!recognized) throw new NoText();
            RemoteStorage.checkCancelled(cancelled);
        }
    }

    private static void checkCount(int count) throws IOException {
        if (count < 1 || count > PAGE_LIMIT) throw new IOException("OCR page limit");
    }

    private static float renderScale(int width, int height, float scale) {
        return renderScale(width, height, scale, EDGE_LIMIT, PIXEL_LIMIT);
    }

    private static float renderScale(int width, int height, float scale, int edgeLimit, long pixelLimit) {
        return Math.min(scale, Math.min(edgeLimit / (float) Math.max(width, height),
                (float) Math.sqrt(pixelLimit / ((double) width * height))));
    }

    private static Bitmap render(PdfRenderer.Page page, int requestedDpi, boolean docx) {
        float scale = renderScale(page.getWidth(), page.getHeight(), (requestedDpi <= 0 ? DPI : requestedDpi) / 72f,
                docx ? DOCX_EDGE_LIMIT : EDGE_LIMIT, docx ? DOCX_PIXEL_LIMIT : PIXEL_LIMIT);
        int width = Math.max(1, Math.round(page.getWidth() * scale));
        int height = Math.max(1, Math.round(page.getHeight() * scale));
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            bitmap.eraseColor(Color.WHITE);
            page.render(bitmap, null, null, docx ? PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY : PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
            return bitmap;
        } catch (RuntimeException failure) {
            bitmap.recycle();
            throw failure;
        }
    }

    private static Recognition recognize(Bitmap image, TessBaseAPI engine, int requestedDpi, boolean geometry, ScanMode mode,
            BooleanSupplier cancelled) throws IOException {
        RemoteStorage.checkCancelled(cancelled);
        int dpi = Math.max(70, requestedDpi);
        int layout = mode == ScanMode.SPARSE ? TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT_OSD : TessBaseAPI.PageSegMode.PSM_AUTO_OSD;
        Recognition normal = recognizeImage(image, engine, dpi, mode == ScanMode.FADED ? "2" : "0", layout, geometry);
        if (normal.confidence() >= 86 && !normal.text().isBlank()) return normal;
        RemoteStorage.checkCancelled(cancelled);
        Recognition contrast = recognizeImage(image, engine, dpi, mode == ScanMode.FADED ? "0" : "2", normal.text().isBlank()
                ? TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT_OSD : layout, geometry);
        boolean comparable = contrast.text().length() * 4L >= normal.text().length() * 3L;
        return !contrast.text().isBlank() && (normal.text().isBlank() || comparable && contrast.confidence() > normal.confidence())
                ? contrast : normal;
    }

    private static Recognition recognizeImage(Bitmap image, TessBaseAPI engine, int dpi, String threshold,
            int layout, boolean geometry) throws IOException {
        try {
            engine.setPageSegMode(layout);
            engine.setVariable("thresholding_method", threshold);
            engine.setVariable("user_defined_dpi", Integer.toString(dpi));
            engine.setImage(image);
            String text = engine.getUTF8Text();
            if (text == null || text.length() > TEXT_LIMIT) throw new IOException("OCR text unavailable or exceeds limit");
            return new Recognition(text, engine.meanConfidence(), geometry && !text.isBlank() ? words(engine, image) : List.of());
        } finally { engine.clear(); }
    }

    private static List<OcrTables.Word> words(TessBaseAPI engine, Bitmap bitmap) throws IOException {
        var iterator = engine.getResultIterator();
        if (iterator == null) return List.of();
        var words = new ArrayList<OcrTables.Word>();
        int width = sampleWidth(bitmap), height = sampleHeight(bitmap);
        float xScale = width / (float) bitmap.getWidth(), yScale = height / (float) bitmap.getHeight();
        int line = 0;
        int level = TessBaseAPI.PageIteratorLevel.RIL_WORD;
        try {
            iterator.begin();
            do {
                if (iterator.isAtBeginningOf(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)) line++;
                String word = iterator.getUTF8Text(level);
                if (word == null || word.isBlank()) continue;
                int[] box = iterator.getBoundingBox(level);
                if (box != null && box.length == 4) {
                    int left = Math.max(0, (int) (box[0] * xScale)), top = Math.max(0, (int) (box[1] * yScale));
                    int right = Math.min(width, (int) Math.ceil(box[2] * xScale));
                    int bottom = Math.min(height, (int) Math.ceil(box[3] * yScale));
                    if (left >= right || top >= bottom) continue;
                    words.add(new OcrTables.Word(word.strip(), left, top, right, bottom, line));
                    if (words.size() > 40_000) throw new IOException("OCR page word limit");
                }
            } while (iterator.next(level));
        } finally { iterator.delete(); }
        return words;
    }

    private static final class Session implements AutoCloseable {
        private final Context context;
        private final Language language;
        private TessBaseAPI engine;

        Session(Context context, Language language) {
            this.context = context;
            this.language = language;
        }

        TessBaseAPI get() throws IOException {
            if (engine == null) {
                String directory = prepare(context, language);
                engine = new TessBaseAPI();
                String languages = language == Language.ENGLISH ? "eng" : "rus+eng";
                if (!engine.init(directory, languages, TessBaseAPI.OEM_LSTM_ONLY)) throw new IOException("Tesseract initialization failed");
            }
            return engine;
        }

        @Override public void close() { if (engine != null) engine.recycle(); }
    }

    private static String textLayer(PdfRenderer.Page page) throws IOException {
        if (android.os.Build.VERSION.SDK_INT < 35) return "";
        var text = new StringBuilder();
        for (var block : page.getTextContents()) {
            String value = block.getText();
            if (value == null || value.isBlank()) continue;
            if (value.length() > TEXT_LIMIT - text.length() - 1) throw new IOException("PDF text layer limit");
            if (text.length() != 0) text.append('\n');
            text.append(value);
        }
        return text.toString();
    }

    private static synchronized String prepare(Context context, Language language) throws IOException {
        var root = context.getFilesDir().toPath().resolve("ocr-best-4.1.0");
        var data = Files.createDirectories(root.resolve("tessdata"));
        installModel(context, data, "eng", Language.ENGLISH.size);
        if (language != Language.ENGLISH) installModel(context, data, language.id, language.size);
        installModel(context, data, "osd", 10_562_727);
        return root.toString();
    }

    private static void installModel(Context context, java.nio.file.Path data, String model, long size) throws IOException {
        String name = model + ".traineddata";
        var path = data.resolve(name);
        if (Files.exists(path) && Files.size(path) == size) return;
        var temporary = Files.createTempFile(data, model, ".tmp");
        try (var input = context.getAssets().open("ocr/" + name)) {
            if (Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING) != size) throw new IOException("Incomplete OCR model");
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }

    private PdfOcr() {}
}
