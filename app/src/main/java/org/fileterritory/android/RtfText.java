package org.fileterritory.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Set;

final class RtfText {
    private static final Set<String> HIDDEN = Set.of("fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "header",
            "footer", "fldinst", "listtable", "listoverridetable", "generator", "xmlnstbl", "datastore");
    private record State(Charset charset, int fallback, boolean skip) {}

    static String read(byte[] bytes, int limit) throws IOException {
        String source = new String(bytes, StandardCharsets.ISO_8859_1);
        if (!source.startsWith("{\\rtf")) throw new IOException("Invalid RTF header");
        State state = new State(Charset.forName("windows-1252"), 1, false);
        var groups = new ArrayDeque<State>();
        var output = new StringBuilder();
        int skip = 0;
        for (int i = 0; i < source.length();) {
            char ch = source.charAt(i++);
            if (ch == '{') {
                if (groups.size() == 128) throw new IOException("RTF group limit");
                groups.push(state);
            } else if (ch == '}') {
                if (groups.isEmpty()) throw new IOException("Invalid RTF group");
                state = groups.pop();
            } else if (ch == '\\' && i < source.length()) {
                char mark = source.charAt(i++);
                if (mark == '\'') {
                    var encoded = new ByteArrayOutputStream();
                    while (true) {
                        if (i + 2 > source.length()) throw new IOException("Truncated RTF byte");
                        int hi = Character.digit(source.charAt(i), 16), lo = Character.digit(source.charAt(i + 1), 16);
                        if (hi < 0 || lo < 0) throw new IOException("Invalid RTF byte");
                        i += 2;
                        if (skip > 0) skip--;
                        else if (!state.skip()) encoded.write(hi * 16 + lo);
                        if (!source.startsWith("\\'", i)) break;
                        i += 2;
                    }
                    output.append(encoded.toString(state.charset()));
                } else if (mark == '*') {
                    state = new State(state.charset(), state.fallback(), true);
                } else if (!Character.isLetter(mark)) {
                    if (skip > 0) skip--;
                    else if (!state.skip()) {
                        if (mark == '{' || mark == '}' || mark == '\\') output.append(mark);
                        else if (mark == '~') output.append('\u00a0');
                        else if (mark == '_') output.append('\u2011');
                    }
                } else {
                    int start = i - 1;
                    while (i < source.length() && Character.isLetter(source.charAt(i))) i++;
                    String word = source.substring(start, i);
                    int numberStart = i;
                    if (i < source.length() && source.charAt(i) == '-') i++;
                    while (i < source.length() && Character.isDigit(source.charAt(i))) i++;
                    int number = 0;
                    if (i > numberStart) {
                        try { number = Integer.parseInt(source.substring(numberStart, i)); }
                        catch (NumberFormatException invalid) { throw new IOException("Invalid RTF number", invalid); }
                    }
                    if (i < source.length() && source.charAt(i) == ' ') i++;
                    if (word.equals("bin")) {
                        if (number < 0 || number > source.length() - i) throw new IOException("Invalid RTF binary field");
                        i += number;
                    } else if (HIDDEN.contains(word)) state = new State(state.charset(), state.fallback(), true);
                    else if (!state.skip()) {
                        switch (word) {
                            case "ansicpg" -> state = new State(codepage(number), state.fallback(), false);
                            case "uc" -> state = new State(state.charset(), Math.max(0, Math.min(16, number)), false);
                            case "u" -> { output.append((char) number); skip = state.fallback(); }
                            case "par", "line", "row", "page" -> output.append('\n');
                            case "tab", "cell" -> output.append('\t');
                            case "emdash" -> output.append('\u2014');
                            case "endash" -> output.append('\u2013');
                            case "bullet" -> output.append('\u2022');
                            default -> { }
                        }
                    }
                }
            } else if (ch != '\n' && ch != '\r') {
                if (skip > 0) skip--;
                else if (!state.skip()) {
                    if (ch < 128) output.append(ch);
                    else output.append(new String(new byte[]{(byte) ch}, state.charset()));
                }
            }
            if (output.length() > limit || Thread.currentThread().isInterrupted()) throw new IOException("RTF limit");
        }
        if (!groups.isEmpty()) throw new IOException("Incomplete RTF");
        return output.toString();
    }

    private static Charset codepage(int number) {
        try { return Charset.forName(number == 65001 ? "UTF-8" : "cp" + number); }
        catch (IllegalArgumentException unavailable) { return Charset.forName("windows-1252"); }
    }

    private RtfText() {}
}
