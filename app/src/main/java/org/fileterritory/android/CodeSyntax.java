package org.fileterritory.android;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class CodeSyntax {
    private static final int TOKEN_LIMIT = 8_000;
    private static final Pattern SCRIPT_END = Pattern.compile("</script(?=[\\s>])", Pattern.CASE_INSENSITIVE);
    private static final Pattern STYLE_END = Pattern.compile("</style(?=[\\s>])", Pattern.CASE_INSENSITIVE);
    private static final Pattern PHP_OPEN = Pattern.compile("<\\?(?:php\\b|=)", Pattern.CASE_INSENSITIVE);

    enum Kind { KEYWORD, STRING, COMMENT, NUMBER, TAG, PROPERTY, VARIABLE }
    record Token(int start, int end, Kind kind) {}

    enum Mode {
        NONE("", ""), HTML("HTML", ""), XML("XML", ""), CONFIG("", ""), JSON("JSON", "true false null"),
        CSS("CSS", "important inherit initial unset revert transparent auto none"),
        PYTHON("Python", "and as assert async await break case class continue def del elif else except False finally for from global if import in is lambda match None nonlocal not or pass raise return True try type while with yield"),
        JAVASCRIPT("JavaScript / TypeScript", "abstract as async await break case catch class const continue debugger declare default delete do else enum export extends false finally for from function get if implements import in infer instanceof interface keyof let namespace new null of override private protected public readonly return satisfies set static super switch this throw true try type typeof undefined unknown var void while with yield"),
        PHP("PHP", "abstract and array as break callable case catch class clone const continue declare default do echo else elseif empty enum extends false final finally fn for foreach function global if implements include include_once instanceof interface isset list match namespace new null or print private protected public readonly require require_once return static switch throw trait true try unset use var while xor yield"),
        JVM("Java / Kotlin", "abstract actual annotation as assert boolean break by byte case catch char class companion const constructor continue data default do double else enum expect extends false final finally float for fun if implements import in instanceof int interface internal is long native new null object open operator out override package private protected public record return sealed short static super suspend switch synchronized this throw throws transient true try typealias val var void volatile when while yield"),
        C_FAMILY("C / C++ / C# / Go / Rust / Swift", "abstract alignas as async auto await bool boolean break byte case catch char class const constexpr continue crate default defer do double dyn else enum extern false final float fn for func goto if impl import in int interface let long match mod mut namespace new nil nullptr override package private protected pub public range readonly ref return self short signed sizeof static string struct super switch template this throw trait true try type typedef uint union unsafe unsigned use using var virtual void volatile where while yield"),
        SHELL("Shell / PowerShell", "begin break case catch cmdlet continue declare do done echo elif else end esac exit export fi for foreach function if in local param process readonly return select set shift then throw trap try unset until while"),
        SCRIPT("Ruby / Lua / Perl / R / Dart", "and as begin break case class def defined do else elsif end ensure false for function if in lambda let local module my next nil not null or redo repeat require rescue return self sub super then true undef unless until var when while yield"),
        HASKELL("Haskell", "case class data deriving do else forall if import in infix instance let module newtype of then type where"),
        OCAML("OCaml / F#", "and as assert begin class do done downto else end exception extern false for fun function if in include inherit let match method module mutable new object of open private rec sig struct then to true try type val virtual when while with yield"),
        ELIXIR("Elixir / Erlang", "after alias and case cond def defmodule defp do else end false fn for if import in nil not or quote receive rescue require true try unless use when with"),
        FORTRAN("Fortran", "allocate call case character contains continue cycle deallocate do else end exit function implicit integer interface logical module none parameter print program real return select stop subroutine then type use where"),
        PASCAL("Pascal / Delphi", "and array begin case class const div do downto else end except false finally for function if implementation in interface mod nil not of or procedure program record repeat then to true try type unit until uses var while with"),
        GRAPHQL("GraphQL", "directive enum extend false fragment implements input interface mutation null on query scalar schema subscription true type union"),
        MARKDOWN("Markdown / AsciiDoc", ""),
        SQL("SQL", "add all alter and as asc between by case check column create cross database default delete desc distinct drop else end exists false foreign from grant group having in index inner insert into is join key left like limit not null offset on or order outer primary references right select set table then true union unique update values view when where with");

        final String label;
        final Set<String> words;

        Mode(String label, String words) {
            this.label = label;
            this.words = words.isEmpty() ? Set.of() : Set.of(words.split(" "));
        }
    }

    static Mode forFile(String filename) {
        if (filename == null) return Mode.NONE;
        String name = filename.toLowerCase(Locale.ROOT);
        if (name.equals("dockerfile") || name.startsWith("dockerfile.") || name.equals("makefile")
                || name.equals("cmakelists.txt") || name.equals(".gitconfig") || name.equals(".gitignore")
                || name.equals(".editorconfig") || name.equals(".env") || name.startsWith(".env.")) return Mode.CONFIG;
        int dot = name.lastIndexOf('.');
        if (dot < 0) return Mode.NONE;
        return switch (name.substring(dot + 1)) {
            case "php", "php3", "php4", "php5", "php7", "php8", "phtml", "inc" -> Mode.PHP;
            case "js", "mjs", "cjs", "jsx", "ts", "mts", "cts", "tsx" -> Mode.JAVASCRIPT;
            case "htm", "html", "xhtml", "vue", "svelte" -> Mode.HTML;
            case "xml", "xsd", "xsl", "xslt", "svg", "plist", "csproj", "fsproj", "resx" -> Mode.XML;
            case "css", "scss", "sass", "less" -> Mode.CSS;
            case "py", "pyw", "pyi" -> Mode.PYTHON;
            case "java", "kt", "kts", "groovy", "gradle", "scala" -> Mode.JVM;
            case "c", "h", "cc", "cpp", "cxx", "hh", "hpp", "hxx", "cs", "go", "rs", "swift", "m", "mm" -> Mode.C_FAMILY;
            case "sh", "bash", "zsh", "fish", "ps1", "psm1", "bat", "cmd" -> Mode.SHELL;
            case "rb", "lua", "pl", "pm", "r", "dart" -> Mode.SCRIPT;
            case "json", "jsonc", "json5", "jsonl", "ndjson", "ipynb" -> Mode.JSON;
            case "config", "cfg", "conf", "cnf", "ini", "toml", "yaml", "yml", "properties", "env", "service" -> Mode.CONFIG;
            case "hs", "lhs" -> Mode.HASKELL;
            case "ml", "mli", "fs", "fsx", "fsi" -> Mode.OCAML;
            case "ex", "exs", "erl", "hrl" -> Mode.ELIXIR;
            case "f", "f90", "f95", "f03", "f08", "for" -> Mode.FORTRAN;
            case "pas", "pp", "dpr", "dpk" -> Mode.PASCAL;
            case "graphql", "gql", "graphqls" -> Mode.GRAPHQL;
            case "md", "markdown", "adoc", "asciidoc", "rst" -> Mode.MARKDOWN;
            case "proto", "zig", "vala", "v", "sv", "hlsl", "glsl" -> Mode.C_FAMILY;
            case "sql", "psql", "ddl" -> Mode.SQL;
            default -> Mode.NONE;
        };
    }

    static Mode resolve(Mode mode, String text) {
        String leading = text.stripLeading();
        if (mode == Mode.CONFIG && leading.startsWith("<")) return Mode.XML;
        if (mode == Mode.NONE && leading.startsWith("#!")) {
            String line = leading.substring(0, lineEnd(leading, 0, leading.length()));
            if (line.contains("python")) return Mode.PYTHON;
            if (line.contains("node") || line.contains("deno") || line.contains("bun")) return Mode.JAVASCRIPT;
            if (line.contains("elixir") || line.contains("escript")) return Mode.ELIXIR;
            if (line.contains("runghc")) return Mode.HASKELL;
            if (line.contains("ruby") || line.contains("perl") || line.contains("lua")) return Mode.SCRIPT;
            if (line.contains("sh") || line.contains("fish")) return Mode.SHELL;
        }
        return mode;
    }

    static List<Token> scan(String text, Mode mode) {
        var scanner = new CodeSyntax(text);
        int end = text.length();
        if (mode == Mode.MARKDOWN) scanner.markdown(end);
        else if (mode == Mode.HTML || mode == Mode.XML || mode == Mode.PHP
                && (PHP_OPEN.matcher(text).find() || text.stripLeading().startsWith("<"))) {
            scanner.markup(mode, end);
        } else if (mode != Mode.NONE) scanner.code(mode, 0, end, false);
        return scanner.tokens;
    }

    private final String text;
    private final ArrayList<Token> tokens = new ArrayList<>();

    private CodeSyntax(String text) { this.text = text; }

    private void add(int start, int end, Kind kind) {
        if (start < end && tokens.size() < TOKEN_LIMIT) tokens.add(new Token(start, end, kind));
    }

    private boolean running() { return tokens.size() < TOKEN_LIMIT && !Thread.currentThread().isInterrupted(); }

    private void markup(Mode mode, int end) {
        int at = 0;
        while (at < end && running()) {
            at = text.indexOf('<', at);
            if (at < 0) return;
            if (text.startsWith("<!--", at)) {
                int stop = after("-->", at + 4, end);
                add(at, stop, Kind.COMMENT);
                at = stop;
            } else if (text.startsWith("<![CDATA[", at)) {
                int stop = after("]]>", at + 9, end);
                add(at, stop, Kind.STRING);
                at = stop;
            } else if (mode != Mode.XML && (text.regionMatches(true, at, "<?php", 0, 5) || text.startsWith("<?=", at))) {
                int start = at + (text.startsWith("<?=", at) ? 3 : 5);
                add(at, start, Kind.TAG);
                at = code(Mode.PHP, start, end, true);
                if (at < end) { add(at, at + 2, Kind.TAG); at += 2; }
            } else {
                at = tag(mode, at, end);
            }
        }
    }

    private int tag(Mode mode, int start, int end) {
        int name = start + 1;
        if (name < end && "/!?".indexOf(text.charAt(name)) >= 0) name++;
        int at = name;
        while (at < end && tagName(text.charAt(at))) at++;
        if (at == name) return name;
        String element = text.substring(name, at).toLowerCase(Locale.ROOT);
        add(start, at, Kind.TAG);
        while (at < end && running()) {
            char ch = text.charAt(at);
            if (ch == '<') return at;
            if (ch == '>') {
                add(at, at + 1, Kind.TAG);
                boolean content = mode != Mode.XML && name == start + 1 && text.charAt(at - 1) != '/';
                if (content && element.equals("script")) return embedded(Mode.JAVASCRIPT, SCRIPT_END, at + 1, end);
                if (content && element.equals("style")) return embedded(Mode.CSS, STYLE_END, at + 1, end);
                return at + 1;
            }
            int token = at++;
            if (ch == '\'' || ch == '"') {
                at = quoteEnd(token, end, ch, 1, false);
                add(token, at, Kind.STRING);
            } else if (tagName(ch)) {
                while (at < end && tagName(text.charAt(at))) at++;
                add(token, at, Kind.PROPERTY);
            }
        }
        return at;
    }

    private int embedded(Mode mode, Pattern close, int start, int end) {
        var matcher = close.matcher(text).region(start, end);
        int stop = matcher.find() ? matcher.start() : end;
        code(mode, start, stop, false);
        return stop;
    }

    private int code(Mode mode, int at, int end, boolean phpClose) {
        while (at < end && running()) {
            if (phpClose && text.startsWith("?>", at)) return at;
            char ch = text.charAt(at);
            int start = at++;
            if (lineComment(mode, start)) {
                at = lineEnd(text, at, end);
                if (phpClose) {
                    for (int next = start; next + 1 < at; next++) {
                        if (text.charAt(next) == '?' && text.charAt(next + 1) == '>') { at = next; break; }
                    }
                }
                add(start, at, Kind.COMMENT);
            } else if (blockComments(mode) && text.startsWith("/*", start)) {
                at = after("*/", start + 2, end);
                add(start, at, Kind.COMMENT);
            } else if (ch == '\'' || ch == '"' || ch == '`' && (mode == Mode.JAVASCRIPT || mode == Mode.C_FAMILY || mode == Mode.SHELL)) {
                int quotes = (mode == Mode.PYTHON || mode == Mode.CONFIG || mode == Mode.JVM) && at + 1 < end
                        && text.charAt(at) == ch && text.charAt(at + 1) == ch ? 3 : 1;
                at = quoteEnd(start, end, ch, quotes, true);
                add(start, at, mode == Mode.JSON && propertyFollows(at, end) ? Kind.PROPERTY : Kind.STRING);
            } else if (mode == Mode.CONFIG && ch == '[' && firstOnLine(start)) {
                at = lineEnd(text, at, end);
                add(start, at, Kind.TAG);
            } else if (Character.isDigit(ch) && (start == 0 || !wordPart(text.charAt(start - 1)))) {
                while (at < end && (wordPart(text.charAt(at)) || text.charAt(at) == '.')) at++;
                add(start, at, Kind.NUMBER);
            } else if (Character.isLetter(ch) || ch == '_' || ch == '$' || ch == '@' && mode == Mode.CSS) {
                while (at < end && (wordPart(text.charAt(at)) || text.charAt(at) == '-' && (mode == Mode.CSS || mode == Mode.CONFIG))) at++;
                word(mode, start, at, end, ch);
            }
        }
        return at;
    }

    private void word(Mode mode, int start, int at, int end, char first) {
        if (first == '$' && (mode == Mode.PHP || mode == Mode.SHELL || mode == Mode.CSS || mode == Mode.SCRIPT)) {
            add(start, at, Kind.VARIABLE);
            return;
        }
        if (mode == Mode.CSS && (first == '@' || propertyFollows(at, end)) || mode == Mode.CONFIG && propertyFollows(at, end)) {
            add(start, at, Kind.PROPERTY);
        } else if (at - start <= 24) {
            String word = text.substring(start, at);
            if (mode == Mode.SQL || mode == Mode.PHP || mode == Mode.SHELL || mode == Mode.PASCAL || mode == Mode.FORTRAN) word = word.toLowerCase(Locale.ROOT);
            if (mode.words.contains(word) || mode == Mode.CONFIG && Mode.JSON.words.contains(word)) add(start, at, Kind.KEYWORD);
        }
    }

    private void markdown(int end) {
        for (int start = 0; start < end;) {
            int stop = lineEnd(text, start, end);
            String line = text.substring(start, stop).stripLeading();
            if (line.startsWith("#") || line.startsWith("=") || line.startsWith(">") || line.startsWith("[")) {
                if (tokens.size() < TOKEN_LIMIT) tokens.add(new Token(start, stop, Kind.TAG));
            }
            start = stop + 1;
        }
    }

    private boolean lineComment(Mode mode, int at) {
        return switch (mode) {
            case PYTHON, SHELL, GRAPHQL -> text.charAt(at) == '#';
            case SCRIPT -> text.charAt(at) == '#' || text.startsWith("--", at) || text.startsWith("//", at);
            case CONFIG -> text.charAt(at) == '#' || text.charAt(at) == ';' && firstOnLine(at);
            case SQL, HASKELL -> text.startsWith("--", at);
            case ELIXIR -> text.charAt(at) == '#' || text.charAt(at) == '%';
            case FORTRAN -> text.charAt(at) == '!';
            case PHP -> text.charAt(at) == '#' && !text.startsWith("#[", at) || text.startsWith("//", at);
            case JAVASCRIPT, JVM, C_FAMILY, JSON -> text.startsWith("//", at);
            default -> false;
        };
    }

    private static boolean blockComments(Mode mode) {
        return switch (mode) {
            case JAVASCRIPT, JVM, C_FAMILY, JSON, CSS, PHP, SQL, SCRIPT -> true;
            default -> false;
        };
    }

    private boolean propertyFollows(int at, int end) {
        while (at < end && (text.charAt(at) == ' ' || text.charAt(at) == '\t')) at++;
        return at < end && (text.charAt(at) == ':' || text.charAt(at) == '=');
    }

    private boolean firstOnLine(int at) {
        while (at > 0 && (text.charAt(at - 1) == ' ' || text.charAt(at - 1) == '\t')) at--;
        return at == 0 || text.charAt(at - 1) == '\n' || text.charAt(at - 1) == '\r';
    }

    private int quoteEnd(int start, int end, char quote, int quotes, boolean escapes) {
        boolean multiline = !escapes || quotes == 3 || quote == '`';
        for (int at = start + quotes; at < end; at++) {
            char ch = text.charAt(at);
            if (escapes && ch == '\\') { at++; continue; }
            if (!multiline && (ch == '\n' || ch == '\r')) return at;
            if (ch == quote && (quotes == 1 || at + 2 < end && text.charAt(at + 1) == quote && text.charAt(at + 2) == quote)) {
                return at + quotes;
            }
        }
        return end;
    }

    private int after(String marker, int start, int end) {
        int close = text.indexOf(marker, start);
        return close < 0 ? end : Math.min(end, close + marker.length());
    }

    private static int lineEnd(String text, int start, int end) {
        while (start < end && text.charAt(start) != '\n' && text.charAt(start) != '\r') start++;
        return start;
    }

    private static boolean tagName(char ch) { return wordPart(ch) || ch == ':' || ch == '-' || ch == '.' || ch == '@'; }
    private static boolean wordPart(char ch) { return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$'; }
}
