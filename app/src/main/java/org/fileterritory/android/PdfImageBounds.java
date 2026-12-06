package org.fileterritory.android;

import android.graphics.Path;
import android.graphics.PointF;
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine;
import com.tom_roush.pdfbox.cos.COSName;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Maps PDF image objects to the same top-left coordinate space as the OCR raster. */
final class PdfImageBounds extends PDFGraphicsStreamEngine {
    private final PDRectangle crop;
    private final int rotation, width, height;
    private final ArrayList<OcrPageLayout.Box> images = new ArrayList<>();
    private PointF current;

    private PdfImageBounds(PDPage page, int width, int height) {
        super(page);
        crop = page.getCropBox();
        rotation = page.getRotation();
        this.width = width;
        this.height = height;
    }

    static List<OcrPageLayout.Box> read(PDPage page, int width, int height) throws IOException {
        var reader = new PdfImageBounds(page, width, height);
        reader.processPage(page);
        return reader.images;
    }

    @Override public void drawImage(PDImage image) {
        if (images.size() >= 64) return;
        var matrix = getGraphicsState().getCurrentTransformationMatrix();
        float left = width, top = height, right = 0, bottom = 0;
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                PointF point = matrix.transformPoint(x, y);
                float h = (point.x - crop.getLowerLeftX()) / crop.getWidth();
                float v = (point.y - crop.getLowerLeftY()) / crop.getHeight();
                float px = switch (rotation) { case 90 -> v; case 180 -> 1 - h; case 270 -> 1 - v; default -> h; };
                float py = switch (rotation) { case 90 -> h; case 180 -> v; case 270 -> 1 - h; default -> 1 - v; };
                left = Math.min(left, px * width);
                top = Math.min(top, py * height);
                right = Math.max(right, px * width);
                bottom = Math.max(bottom, py * height);
            }
        }
        var box = new OcrPageLayout.Box(Math.max(0, (int) Math.floor(left)), Math.max(0, (int) Math.floor(top)),
                Math.min(width, (int) Math.ceil(right)), Math.min(height, (int) Math.ceil(bottom)));
        if (box.width() >= 4 && box.height() >= 4 && !OcrPageLayout.pageImage(box, width, height) && !images.contains(box)) {
            images.add(box);
        }
    }

    @Override public void appendRectangle(PointF a, PointF b, PointF c, PointF d) { current = a; }
    @Override public void clip(Path.FillType rule) {}
    @Override public void moveTo(float x, float y) { current = new PointF(x, y); }
    @Override public void lineTo(float x, float y) { current = new PointF(x, y); }
    @Override public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) { current = new PointF(x3, y3); }
    @Override public PointF getCurrentPoint() { return current; }
    @Override public void closePath() {}
    @Override public void endPath() { current = null; }
    @Override public void strokePath() { endPath(); }
    @Override public void fillPath(Path.FillType rule) { endPath(); }
    @Override public void fillAndStrokePath(Path.FillType rule) { endPath(); }
    @Override public void shadingFill(COSName shadingName) {}
}
