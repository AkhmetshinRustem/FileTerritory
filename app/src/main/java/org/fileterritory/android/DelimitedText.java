package org.fileterritory.android;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class DelimitedText {
    static List<List<String>> parse(String text, char separator) throws IOException {
        var rows = new ArrayList<List<String>>();
        var row = new ArrayList<String>();
        var cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch != '"') cell.append(ch);
                else if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                else quoted = false;
            } else if (ch == '"' && cell.length() == 0) quoted = true;
            else if (ch == separator || ch == '\n' || ch == '\r') {
                row.add(cell.toString());
                cell.setLength(0);
                if (ch != separator) {
                    rows.add(row);
                    row = new ArrayList<>();
                    if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                }
            } else cell.append(ch);
            if (rows.size() > 100_000 || row.size() > 2048 || Thread.currentThread().isInterrupted()) throw new IOException("Table limit");
        }
        if (quoted) throw new IOException("Unterminated quoted cell");
        if (cell.length() != 0 || !row.isEmpty() || text.endsWith("\"")) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    private DelimitedText() {}
}
