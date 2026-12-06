package org.fileterritory.android;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.LinkedHashMap;

final class OcrPageLayout {
    record Box(int left, int top, int right, int bottom) {
        int width() { return right - left; }
        int height() { return bottom - top; }
        boolean contains(int x, int y) { return x >= left && x < right && y >= top && y < bottom; }
        boolean overlaps(Box other) { return left < other.right && other.left < right && top < other.bottom && other.top < bottom; }
        Box union(Box other) {
            return new Box(Math.min(left, other.left), Math.min(top, other.top),
                    Math.max(right, other.right), Math.max(bottom, other.bottom));
        }
    }

    record Line(String text, Box bounds, double glyphHeight) {}

    static List<Line> lines(List<OcrTables.Word> words) {
        var grouped = new LinkedHashMap<Integer, List<OcrTables.Word>>();
        for (var word : words) grouped.computeIfAbsent(word.line(), key -> new ArrayList<>()).add(word);
        var result = new ArrayList<Line>();
        for (var row : grouped.values()) {
            row.sort(Comparator.comparingInt(OcrTables.Word::left));
            var text = new StringBuilder();
            Box bounds = null;
            int previous = 0, height = 0, count = 0;
            for (var word : row) {
                var box = box(word);
                if (bounds != null && word.left() - previous > Math.max(12, 2 * height / count)) {
                    result.add(new Line(text.toString(), bounds, (double) height / count));
                    text.setLength(0);
                    bounds = null;
                    height = count = 0;
                }
                if (bounds != null) text.append(' ');
                text.append(word.text());
                bounds = bounds == null ? box : bounds.union(box);
                height += box.height();
                count++;
                previous = box.right();
            }
            if (bounds != null) result.add(new Line(text.toString(), bounds, (double) height / count));
        }
        result.sort(Comparator.comparingInt((Line line) -> line.bounds().top()).thenComparingInt(line -> line.bounds().left()));
        return result;
    }

    static Box box(OcrTables.Word word) {
        return new Box(word.left(), word.top(), word.right(), word.bottom());
    }

    static Box box(OcrTables.Table table) {
        var cols = table.columns();
        var rows = table.rows();
        return new Box(cols[0], rows[0], cols[cols.length - 1], rows[rows.length - 1]);
    }

    static boolean pageImage(Box bounds, int width, int height) {
        return bounds.width() >= width * .80 && bounds.height() >= height * .80;
    }

    // Find figure regions on image-only pages after masking the recognized text and tables.
    static List<Box> figures(int[] pixels, int width, int height, List<OcrTables.Word> words, List<Box> excluded) {
        int step = Math.max(3, Math.max(width, height) / 200);
        int columns = (width + step - 1) / step, rows = (height + step - 1) / step;
        int[] tiles = new int[columns * rows];
        int[] counts = new int[tiles.length];
        for (int y = 0; y < height; y++) {
            int row = y / step * columns;
            for (int x = 0; x < width; x++) {
                int rgb = pixels[y * width + x];
                int red = rgb >> 16 & 255, green = rgb >> 8 & 255, blue = rgb & 255;
                if (red + green + blue < 630 || Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue)) > 24) {
                    counts[row + x / step]++;
                }
            }
        }
        for (int i = 0; i < tiles.length; i++) tiles[i] = counts[i] * 3 > step * step ? 1 : 0;
        for (var word : words) mask(tiles, columns, rows, step, box(word), 1);
        for (var box : excluded) mask(tiles, columns, rows, step, box, 1);
        int[] queue = new int[tiles.length];
        var result = new ArrayList<Box>();
        for (int i = 0; i < tiles.length && result.size() < 32; i++) {
            if (tiles[i] != 1) continue;
            queue[0] = i;
            tiles[i] = 0;
            int size = 1, left = columns, top = rows, right = 0, bottom = 0;
            for (int j = 0; j < size; j++) {
                int x = queue[j] % columns, y = queue[j] / columns;
                left = Math.min(left, x); right = Math.max(right, x);
                top = Math.min(top, y); bottom = Math.max(bottom, y);
                if (x > 0) size = add(tiles, queue, size, queue[j] - 1);
                if (x + 1 < columns) size = add(tiles, queue, size, queue[j] + 1);
                if (y > 0) size = add(tiles, queue, size, queue[j] - columns);
                if (y + 1 < rows) size = add(tiles, queue, size, queue[j] + columns);
            }
            var bounds = new Box(left * step, top * step, Math.min(width, (right + 1) * step), Math.min(height, (bottom + 1) * step));
            if (bounds.width() < Math.max(26, width / 35) || bounds.height() < Math.max(24, height / 40)
                    || size * 4 < (right + 1 - left) * (bottom + 1 - top) || pageImage(bounds, width, height)) continue;
            if (words.stream().anyMatch(word -> bounds.overlaps(box(word))) || excluded.stream().anyMatch(bounds::overlaps)) continue;
            result.add(bounds);
        }
        return result;
    }

    private static int add(int[] tiles, int[] queue, int size, int index) {
        if (tiles[index] == 1) {
            tiles[index] = 0;
            queue[size++] = index;
        }
        return size;
    }

    private static void mask(int[] tiles, int columns, int rows, int step, Box box, int padding) {
        int left = Math.max(0, box.left() / step - padding);
        int right = Math.min(columns, (box.right() + step - 1) / step + padding);
        int bottom = Math.min(rows, (box.bottom() + step - 1) / step + padding);
        for (int y = Math.max(0, box.top() / step - padding); y < bottom; y++) {
            if (left < right) Arrays.fill(tiles, y * columns + left, y * columns + right, 0);
        }
    }

    private OcrPageLayout() {}
}
