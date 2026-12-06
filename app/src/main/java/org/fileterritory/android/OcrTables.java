package org.fileterritory.android;

import java.util.ArrayList;
import java.util.List;
import java.util.Arrays;

final class OcrTables {
    record Word(String text, int left, int top, int right, int bottom, int line) {
        int x() { return (left + right) / 2; }
        int y() { return (top + bottom) / 2; }
    }
    record Table(int[] rows, int[] columns, int[] owners, int[] rowSpans, int[] columnSpans) {}
    enum Merge { NONE, START, CONTINUE }
    record Cell(String text, int column, int span, Merge merge) {}
    record FilledTable(Table geometry, List<List<Cell>> cells) {}
    record Content(List<Word> words, List<FilledTable> tables) {}
    private record Rule(int axis, int first, int last, int thickness) {
        boolean reaches(int point) { return point >= first - 4 && point <= last + 4; }
    }

    static List<Table> detect(int[] pixels, int width, int height) {
        var horizontal = rules(pixels, width, height, false);
        var vertical = rules(pixels, width, height, true);
        if (horizontal.size() > 180 || vertical.size() > 180) return List.of();
        int[] groups = new int[horizontal.size() + vertical.size()];
        for (int i = 0; i < groups.length; i++) groups[i] = i;
        for (int r = 0; r < horizontal.size(); r++) {
            for (int c = 0; c < vertical.size(); c++) {
                if (crosses(horizontal.get(r), vertical.get(c))) groups[root(groups, r)] = root(groups, horizontal.size() + c);
            }
        }
        var tables = new ArrayList<Table>();
        for (int i = horizontal.size(); i < groups.length; i++) {
            if (groups[i] != i) continue;
            var rows = new ArrayList<Rule>();
            var cols = new ArrayList<Rule>();
            for (int r = 0; r < horizontal.size(); r++) if (root(groups, r) == i) rows.add(horizontal.get(r));
            for (int c = horizontal.size(); c < groups.length; c++) if (root(groups, c) == i) cols.add(vertical.get(c - horizontal.size()));
            var table = grid(rows, cols);
            if (table != null) tables.add(table);
        }
        return tables;
    }

    private static Table grid(List<Rule> horizontal, List<Rule> vertical) {
        int[] rows = axes(horizontal);
        int[] cols = axes(vertical);
        int rowCount = rows.length - 1;
        int colCount = cols.length - 1;
        int size = rowCount * colCount;
        if (rowCount < 1 || colCount < 1 || size < 2 || size > 1600 || colCount > 64) return null;
        if (!separated(rows, 7) || !separated(cols, 12)) return null;
        if (!covered(horizontal, rows[0], cols[0], cols[colCount])
                || !covered(horizontal, rows[rowCount], cols[0], cols[colCount])
                || !covered(vertical, cols[0], rows[0], rows[rowCount])
                || !covered(vertical, cols[colCount], rows[0], rows[rowCount])) return null;
        if (horizontal.stream().anyMatch(rule -> !onGrid(rule, cols))
                || vertical.stream().anyMatch(rule -> !onGrid(rule, rows))) return null;
        int[] owners = new int[size];
        for (int i = 0; i < size; i++) owners[i] = i;
        for (int r = 0; r < rowCount; r++) {
            for (int c = 0; c < colCount; c++) {
                int i = r * colCount + c;
                if (c > 0 && !covered(vertical, cols[c], rows[r], rows[r + 1])) {
                    join(owners, i, i - 1);
                }
                if (r > 0 && !covered(horizontal, rows[r], cols[c], cols[c + 1])) {
                    join(owners, i, i - colCount);
                }
            }
        }
        int[] heights = new int[size];
        int[] widths = new int[size];
        int[] counts = new int[size];
        for (int i = 0; i < size; i++) {
            int owner = owners[i] = root(owners, i);
            heights[owner] = Math.max(heights[owner], i / colCount - owner / colCount + 1);
            widths[owner] = Math.max(widths[owner], i % colCount - owner % colCount + 1);
            counts[owner]++;
        }
        for (int i = 0; i < size; i++) {
            if (counts[i] > 0 && heights[i] * widths[i] != counts[i]) return null;
        }
        return new Table(rows, cols, owners, heights, widths);
    }

    private static void join(int[] owners, int first, int second) {
        int left = root(owners, first);
        int right = root(owners, second);
        owners[Math.max(left, right)] = Math.min(left, right);
    }

    private static boolean onGrid(Rule rule, int[] perpendicular) {
        return Arrays.stream(perpendicular).anyMatch(axis -> Math.abs(axis - rule.first()) <= 5)
                && Arrays.stream(perpendicular).anyMatch(axis -> Math.abs(axis - rule.last()) <= 5);
    }

    private static boolean covered(List<Rule> rules, int axis, int first, int last) {
        return rules.stream().anyMatch(rule -> Math.abs(rule.axis() - axis) <= 3
                && rule.reaches(first) && rule.reaches(last));
    }

    private static boolean separated(int[] axes, int spacing) {
        for (int i = 1; i < axes.length; i++) if (axes[i] - axes[i - 1] < spacing) return false;
        return true;
    }

    private static int[] axes(List<Rule> rules) {
        var axes = new java.util.TreeSet<Integer>();
        for (var rule : rules) {
            var previous = axes.floor(rule.axis());
            if (previous == null || rule.axis() - previous > 3) axes.add(rule.axis());
        }
        return axes.stream().mapToInt(Integer::intValue).toArray();
    }

    private static boolean crosses(Rule row, Rule col) {
        return row.reaches(col.axis()) && col.reaches(row.axis());
    }

    private static int root(int[] groups, int id) {
        while (groups[id] != id) {
            groups[id] = groups[groups[id]];
            id = groups[id];
        }
        return id;
    }

    private static List<Rule> rules(int[] pixels, int width, int height, boolean vertical) {
        int axes = vertical ? width : height;
        int extent = vertical ? height : width;
        int minimum = vertical ? 22 : 44;
        var found = new ArrayList<Rule>();
        for (int axis = 0; axis < axes; axis++) {
            int first = -1;
            int last = -1;
            for (int point = 0; point <= extent; point++) {
                if (point < extent && dark(pixels[vertical ? point * width + axis : axis * width + point])) {
                    if (first < 0) first = point;
                    last = point;
                } else if (first >= 0 && (point - last > 3 || point == extent)) {
                    if (last - first + 1 >= minimum) addRule(found, axis, first, last);
                    if (found.size() > 240) return found;
                    first = -1;
                }
            }
        }
        return found.stream().filter(rule -> rule.thickness() <= 8).toList();
    }

    private static void addRule(List<Rule> found, int axis, int first, int last) {
        for (int i = found.size() - 1; i >= 0; i--) {
            var rule = found.get(i);
            if (axis - rule.axis() == 1 && Math.abs(first - rule.first()) <= 5 && Math.abs(last - rule.last()) <= 5) {
                found.set(i, new Rule(axis, Math.min(first, rule.first()), Math.max(last, rule.last()), rule.thickness() + 1));
                return;
            }
        }
        found.add(new Rule(axis, first, last, 1));
    }

    private static boolean dark(int pixel) {
        return (pixel >> 16 & 255) * 3 + (pixel >> 8 & 255) * 6 + (pixel & 255) < 1450;
    }

    static Content fill(List<Word> words, List<Table> tables) {
        if (tables.isEmpty()) return new Content(words, List.of());
        var filled = new ArrayList<FilledTable>();
        var inside = new boolean[words.size()];
        for (var table : tables) {
            var rows = table.rows();
            var cols = table.columns();
            var cells = new ArrayList<List<Cell>>();
            var cellWords = new Lines[(rows.length - 1) * (cols.length - 1)];
            boolean containsText = false;
            for (int j = 0; j < words.size(); j++) {
                var word = words.get(j);
                int r = interval(rows, word.y());
                int c = interval(cols, word.x());
                if (inside[j] || r < 0 || c < 0) continue;
                inside[j] = true;
                containsText = true;
                int cell = table.owners()[r * (cols.length - 1) + c];
                if (cellWords[cell] == null) cellWords[cell] = new Lines();
                cellWords[cell].add(word);
            }
            if (!containsText) continue;
            for (int r = 0; r < rows.length - 1; r++) {
                var row = new ArrayList<Cell>();
                for (int c = 0; c < cols.length - 1;) {
                    int position = r * (cols.length - 1) + c;
                    int owner = table.owners()[position];
                    int span = table.columnSpans()[owner];
                    var cell = cellWords[owner];
                    Merge merge = table.rowSpans()[owner] == 1 ? Merge.NONE : owner == position ? Merge.START : Merge.CONTINUE;
                    row.add(new Cell(cell == null || merge == Merge.CONTINUE ? "" : cell.text.toString(), c, span, merge));
                    c += span;
                }
                cells.add(row);
            }
            filled.add(new FilledTable(table, cells));
        }
        var outside = new ArrayList<Word>();
        for (int i = 0; i < words.size(); i++) {
            if (!inside[i]) outside.add(words.get(i));
        }
        return new Content(outside, filled);
    }

    private static int interval(int[] axes, int point) {
        int position = Arrays.binarySearch(axes, point);
        int interval = position >= 0 ? position : -position - 2;
        return interval < axes.length - 1 ? interval : -1;
    }

    private static final class Lines {
        final StringBuilder text = new StringBuilder();
        int previousLine;

        void add(Word word) {
            if (text.length() > 0) text.append(previousLine == word.line() ? ' ' : '\n');
            text.append(word.text());
            previousLine = word.line();
        }
    }

    private OcrTables() {}
}
