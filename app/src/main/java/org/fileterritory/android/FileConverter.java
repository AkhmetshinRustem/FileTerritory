package org.fileterritory.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import com.antonkarpenko.ffmpegkit.FFmpegKit;
import com.antonkarpenko.ffmpegkit.ReturnCode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class FileConverter {
    private static final long MEDIA_LIMIT = 2L << 30;
    private static final int TEXT_LIMIT = 2 * 1024 * 1024;
    private static final int PAGE_WIDTH = 595, PAGE_HEIGHT = 842, MARGIN = 45;
    record Progress(int phase, int done, int total, long mediaMillis) {}

    static void convert(Context context, Uri source, String extension, ConversionFormats.Category category,
            Uri destination, ConversionFormats.Format format, ConversionFormats.MediaSettings mediaSettings, PdfOcr.Settings ocr,
            BooleanSupplier cancelled, Consumer<Progress> progress) throws IOException {
        progress.accept(new Progress(R.string.conversion_reading, 0, 0, 0));
        if (format.muxer != null) {
            media(context, source, extension, destination, format, mediaSettings, cancelled, progress);
            return;
        }
        try (var output = RemoteDocumentsProvider.openOutput(context.getContentResolver(), destination, "wt")) {
            if (output == null) throw new IOException("No output stream");
            switch (category) {
                case PDF -> pdf(context, source, output, format, ocr, cancelled, progress);
                case IMAGE -> {
                    if (format == ConversionFormats.Format.PDF) imagePdf(context, source, output);
                    else if (format == ConversionFormats.Format.DOCX || format == ConversionFormats.Format.TXT) {
                        progress.accept(new Progress(R.string.conversion_recognizing, 0, 1, 0));
                        PdfOcr.image(context, source, extension, output, format == ConversionFormats.Format.DOCX, ocr, cancelled);
                        progress.accept(new Progress(R.string.conversion_writing, 1, 1, 0));
                    } else throw new IOException("Unsupported image destination");
                }
                case DOCUMENT, TABLE -> document(context, source, extension, output, format, cancelled);
                default -> throw new IOException("Unsupported conversion");
            }
            RemoteStorage.checkCancelled(cancelled);
        }
    }

    private static void media(Context context, Uri source, String extension, Uri destination,
            ConversionFormats.Format format, ConversionFormats.MediaSettings settings, BooleanSupplier cancelled,
            Consumer<Progress> progress) throws IOException {
        Path cache = Files.createTempDirectory(context.getCacheDir().toPath(), "convert-");
        Path staged = cache.resolve(extension.matches("[a-z0-9]{1,12}") ? "source." + extension : "source.bin");
        Path result = cache.resolve("result." + format.extension);
        try {
            try (var input = context.getContentResolver().openInputStream(source); var output = Files.newOutputStream(staged)) {
                if (input == null) throw new IOException("No media input");
                stream(input, output, MEDIA_LIMIT, cancelled);
            }
            var complete = new CountDownLatch(1);
            RemoteStorage.checkCancelled(cancelled);
            progress.accept(new Progress(R.string.convert_action, 0, 0, 0));
            var session = FFmpegKit.executeWithArgumentsAsync(ConversionFormats.mediaArguments(format, staged.toString(), result.toString(), settings),
                    ignored -> complete.countDown(), null, stat -> progress.accept(
                            new Progress(R.string.convert_action, 0, 0, (long) stat.getTime())));
            try {
                while (!complete.await(180, TimeUnit.MILLISECONDS)) {
                    if (cancelled.getAsBoolean()) FFmpegKit.cancel(session.getSessionId());
                }
            } catch (InterruptedException stopped) {
                FFmpegKit.cancel(session.getSessionId());
                Thread.currentThread().interrupt();
                throw new IOException("Conversion interrupted", stopped);
            }
            RemoteStorage.checkCancelled(cancelled);
            if (!ReturnCode.isSuccess(session.getReturnCode()) || !Files.isRegularFile(result)
                    || Files.size(result) == 0 || Files.size(result) >= MEDIA_LIMIT - 16L * 1024 * 1024) {
                throw new IOException("Media could not be converted");
            }
            progress.accept(new Progress(R.string.conversion_writing, 0, 0, 0));
            try (var input = Files.newInputStream(result); var output = RemoteDocumentsProvider.openOutput(context.getContentResolver(), destination, "wt")) {
                if (output == null) throw new IOException("No media output");
                stream(input, output, MEDIA_LIMIT, cancelled);
            }
        } finally {
            Files.deleteIfExists(result);
            Files.deleteIfExists(staged);
            Files.deleteIfExists(cache);
        }
    }

    static Bitmap decodeScan(Context context, Uri source, String extension, BooleanSupplier cancelled) throws IOException {
        String demuxer = switch (extension) {
            case "tif", "tiff" -> "tiff_pipe";
            case "bmp", "dib" -> "bmp_pipe";
            case "pbm" -> "pbm_pipe";
            case "pgm" -> "pgm_pipe";
            case "ppm" -> "ppm_pipe";
            case "pnm" -> "";
            case "psd" -> "psd_pipe";
            case "qoi" -> "qoi_pipe";
            case "jp2", "j2k" -> "j2k_pipe";
            case "exr" -> "exr_pipe";
            default -> throw new IOException("Unsupported scan format");
        };
        Path cache = Files.createTempDirectory(context.getCacheDir().toPath(), "ocr-scan-");
        Path staged = cache.resolve("scan");
        Path result = cache.resolve("frame.png");
        try {
            try (var input = context.getContentResolver().openInputStream(source); var output = Files.newOutputStream(staged)) {
                if (input == null) throw new IOException("Scan unavailable");
                stream(input, output, 128L * 1024 * 1024, cancelled);
            }
            var complete = new CountDownLatch(1);
            String[] arguments = {"-nostdin", "-v", "error", "-protocol_whitelist", "file,pipe",
                    "-max_pixels", "40000000", "-f", demuxer, "-i", staged.toString(), "-frames:v", "1",
                    "-vf", "scale=w='min(4096,iw)':h='min(4096,ih)':force_original_aspect_ratio=decrease", result.toString()};
            var command = new ArrayList<>(java.util.Arrays.asList(arguments));
            if (demuxer.isEmpty()) {
                int format = command.indexOf("-f");
                command.set(format, "-format_whitelist");
                command.set(format + 1, "pbm_pipe,pgm_pipe,ppm_pipe");
            }
            var session = FFmpegKit.executeWithArgumentsAsync(command.toArray(String[]::new), ignored -> complete.countDown());
            try {
                while (!complete.await(180, TimeUnit.MILLISECONDS)) if (cancelled.getAsBoolean()) FFmpegKit.cancel(session.getSessionId());
            } catch (InterruptedException interrupted) {
                FFmpegKit.cancel(session.getSessionId());
                Thread.currentThread().interrupt();
                throw new IOException("Scan decoding interrupted", interrupted);
            }
            RemoteStorage.checkCancelled(cancelled);
            if (!ReturnCode.isSuccess(session.getReturnCode())) throw new IOException("Scan decoding failed");
            Bitmap bitmap = android.graphics.BitmapFactory.decodeFile(result.toString());
            if (bitmap == null) throw new IOException("Scan decoding failed");
            return bitmap;
        } finally {
            Files.deleteIfExists(result);
            Files.deleteIfExists(staged);
            Files.deleteIfExists(cache);
        }
    }

    private static void stream(InputStream input, OutputStream output, long limit, BooleanSupplier cancelled) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        while (true) {
            RemoteStorage.checkCancelled(cancelled);
            int count = input.read(buffer);
            if (count == -1) return;
            total += count;
            if (total > limit) throw new IOException("Media size limit");
            output.write(buffer, 0, count);
        }
    }

    private static void pdf(Context context, Uri source, OutputStream output, ConversionFormats.Format format,
            PdfOcr.Settings ocr, BooleanSupplier cancelled, Consumer<Progress> progress) throws IOException {
        var descriptor = context.getContentResolver().openFileDescriptor(source, "r");
        if (descriptor == null) throw new IOException("No PDF source");
        PdfRenderer renderer;
        try { renderer = new PdfRenderer(descriptor); }
        catch (IOException | RuntimeException failed) { descriptor.close(); throw failed; }
        try (renderer) {
            int total = renderer.getPageCount();
            int phase = format == ConversionFormats.Format.DOCX || format == ConversionFormats.Format.TXT
                    ? R.string.conversion_recognizing : R.string.convert_action;
            progress.accept(new Progress(phase, 0, total, 0));
            IntConsumer completedPages = done -> progress.accept(new Progress(done == total ? R.string.conversion_writing : phase,
                    done, total, 0));
            if (format == ConversionFormats.Format.DOCX) {
                PdfOcr.convert(context, source, renderer, output, ocr, cancelled, completedPages);
            } else if (format == ConversionFormats.Format.TXT) {
                var writer = new java.io.BufferedWriter(new java.io.OutputStreamWriter(output, StandardCharsets.UTF_8));
                boolean[] first = {true};
                PdfOcr.process(context, renderer, ocr, cancelled, completedPages, text -> {
                    if (!first[0]) writer.write("\n\f\n");
                    writer.write(text);
                    first[0] = false;
                });
                writer.flush();
            } else if (format.category == ConversionFormats.Category.PDF) {
                boolean png = format == ConversionFormats.Format.PDF_PNG;
                int count = renderer.getPageCount();
                if (count < 1 || count > PdfOcr.PAGE_LIMIT) throw new IOException("PDF page limit");
                try (var zip = new ZipOutputStream(output)) {
                    for (int i = 0; i < count; i++) {
                        RemoteStorage.checkCancelled(cancelled);
                        try (var page = renderer.openPage(i)) {
                            float factor = Math.min(3, 2880f / Math.max(page.getWidth(), page.getHeight()));
                            Bitmap bitmap = Bitmap.createBitmap(Math.max(1, (int) (page.getWidth() * factor)),
                                    Math.max(1, (int) (page.getHeight() * factor)), Bitmap.Config.ARGB_8888);
                            try {
                                bitmap.eraseColor(Color.WHITE);
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                                zip.putNextEntry(new ZipEntry(String.format(java.util.Locale.ROOT, "page-%03d.%s", i + 1, png ? "png" : "jpg")));
                                if (!bitmap.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 90, zip)) {
                                    throw new IOException("Could not encode PDF page");
                                }
                                zip.closeEntry();
                            } finally { bitmap.recycle(); }
                        }
                        completedPages.accept(i + 1);
                    }
                }
            } else throw new IOException("Unsupported PDF destination");
        }
    }

    private static void imagePdf(Context context, Uri source, OutputStream output) throws IOException {
        Bitmap bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(), source), (decoder, info, image) -> {
            int width = info.getSize().getWidth(), height = info.getSize().getHeight();
            float scale = Math.min(1, 3072f / Math.max(width, height));
            decoder.setTargetSize(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        var pdf = new PdfDocument();
        try {
            var page = pdf.startPage(new PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, 1).create());
            float scale = Math.min((PAGE_WIDTH - 2f * MARGIN) / bitmap.getWidth(), (PAGE_HEIGHT - 2f * MARGIN) / bitmap.getHeight());
            float width = bitmap.getWidth() * scale, height = bitmap.getHeight() * scale;
            page.getCanvas().drawColor(Color.WHITE);
            page.getCanvas().drawBitmap(bitmap, null, new RectF((PAGE_WIDTH - width) / 2, (PAGE_HEIGHT - height) / 2,
                    (PAGE_WIDTH + width) / 2, (PAGE_HEIGHT + height) / 2), new Paint(Paint.FILTER_BITMAP_FLAG));
            pdf.finishPage(page);
            pdf.writeTo(output);
        } finally { pdf.close(); bitmap.recycle(); }
    }

    private static void document(Context context, Uri source, String extension, OutputStream output,
            ConversionFormats.Format format, BooleanSupplier cancelled) throws IOException {
        String text;
        try (var input = context.getContentResolver().openInputStream(source)) {
            if (input == null) throw new IOException("No document input");
            if (ConversionFormats.office(extension)) text = OfficeText.read(input, extension);
            else {
                byte[] data = input.readNBytes(TEXT_LIMIT + 1);
                if (data.length > TEXT_LIMIT) throw new IOException("Text input limit");
                text = TextEncoding.detect(data).decode(data);
                if (extension.equals("html") || extension.equals("htm") || extension.equals("xhtml")) {
                    text = android.text.Html.fromHtml(text, android.text.Html.FROM_HTML_MODE_LEGACY).toString();
                }
            }
        }
        RemoteStorage.checkCancelled(cancelled);
        if (format.category == ConversionFormats.Category.TABLE) {
            delimited(text, extension.equals("csv") ? ',' : '\t', format, output);
            return;
        }
        switch (format) {
            case PDF -> textPdf(text, output, cancelled);
            case DOCX -> {
                try (var docx = new DocxWriter(output)) { docx.page(text); docx.finish(); }
            }
            case HTML -> {
                String escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
                output.write(("<!doctype html><meta charset=\"utf-8\"><pre>" + escaped + "</pre>").getBytes(StandardCharsets.UTF_8));
            }
            case TXT, MD -> output.write(text.getBytes(StandardCharsets.UTF_8));
            default -> throw new IOException("Unsupported document destination");
        }
    }

    private static void delimited(String text, char separator, ConversionFormats.Format format, OutputStream stream) throws IOException {
        List<List<String>> rows = DelimitedText.parse(text, separator);
        var writer = new java.io.BufferedWriter(new java.io.OutputStreamWriter(stream, StandardCharsets.UTF_8));
        if (format == ConversionFormats.Format.JSON) {
            var json = new android.util.JsonWriter(writer);
            json.beginArray();
            for (var row : rows) {
                json.beginArray();
                for (String cell : row) json.value(cell);
                json.endArray();
            }
            json.endArray();
            json.flush();
            return;
        }
        char delimiter = format == ConversionFormats.Format.CSV ? ',' : '\t';
        for (var row : rows) {
            for (int i = 0; i < row.size(); i++) {
                if (i > 0) writer.write(delimiter);
                String cell = row.get(i);
                if (cell.indexOf(delimiter) >= 0 || cell.indexOf('"') >= 0 || cell.indexOf('\n') >= 0 || cell.indexOf('\r') >= 0) {
                    writer.write('"'); writer.write(cell.replace("\"", "\"\"")); writer.write('"');
                } else writer.write(cell);
            }
            writer.newLine();
        }
        writer.flush();
    }

    private static void textPdf(String text, OutputStream output, BooleanSupplier cancelled) throws IOException {
        var paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(11);
        int bodyHeight = PAGE_HEIGHT - 2 * MARGIN;
        StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint, PAGE_WIDTH - 2 * MARGIN)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
        var pdf = new PdfDocument();
        try {
            int number = 1;
            for (int start = 0; start < layout.getLineCount();) {
                RemoteStorage.checkCancelled(cancelled);
                if (number > PdfOcr.PAGE_LIMIT) throw new IOException("PDF page limit");
                int startTop = layout.getLineTop(start);
                int end = start + 1;
                while (end < layout.getLineCount() && layout.getLineBottom(end) - startTop <= bodyHeight) end++;
                var page = pdf.startPage(new PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, number++).create());
                var canvas = page.getCanvas();
                canvas.clipRect(MARGIN, MARGIN, PAGE_WIDTH - MARGIN, MARGIN + layout.getLineTop(end) - startTop);
                canvas.translate(MARGIN, MARGIN - startTop);
                layout.draw(canvas);
                pdf.finishPage(page);
                start = end;
            }
            pdf.writeTo(output);
        } finally { pdf.close(); }
    }

    private FileConverter() {}
}
