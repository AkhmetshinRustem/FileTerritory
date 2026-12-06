package org.fileterritory.android;

import java.util.ArrayList;
import java.util.List;

final class DiskTreemap {
    record Cell(double x, double y, double width, double height) {}

    // Each row is placed against the shorter side, minimizing its worst aspect ratio.
    static List<Cell> layout(List<Long> weights, int width, int height) {
        var cells = new ArrayList<Cell>(weights.size());
        if (weights.isEmpty() || width <= 0 || height <= 0) return cells;
        double total = 0;
        for (long weight : weights) total += weight;
        if (total <= 0) return cells;
        double scale = (double) width * height / total;
        double x = 0, y = 0, w = width, h = height;
        int start = 0;
        while (start < weights.size()) {
            boolean vertical = w >= h;
            double side = vertical ? h : w;
            if (side <= 0) break;
            double largest = weights.get(start) * scale;
            double smallest = largest;
            double area = largest;
            int end = start + 1;
            while (end < weights.size()) {
                double next = weights.get(end) * scale;
                double min = Math.min(smallest, next), max = Math.max(largest, next);
                if (worst(side, area + next, max, min) > worst(side, area, largest, smallest)) break;
                area += next;
                smallest = min;
                largest = max;
                end++;
            }
            double thickness = end == weights.size() ? (vertical ? w : h) : area / side;
            double offset = 0;
            for (int i = start; i < end; i++) {
                double length = i + 1 == end ? side - offset : weights.get(i) * scale / thickness;
                cells.add(vertical ? new Cell(x, y + offset, thickness, length)
                        : new Cell(x + offset, y, length, thickness));
                offset += length;
            }
            if (vertical) { x += thickness; w -= thickness; }
            else { y += thickness; h -= thickness; }
            start = end;
        }
        return cells;
    }

    private static double worst(double side, double area, double max, double min) {
        double ratio = side / area;
        return Math.max(max * ratio * ratio, 1 / (min * ratio * ratio));
    }

    private DiskTreemap() {}
}
