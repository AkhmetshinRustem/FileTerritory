package org.fileterritory.android;

import android.webkit.MimeTypeMap;
import java.util.Locale;

final class FileTypes {
    private static final String UNKNOWN = "application/octet-stream";

    static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1
                ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    static String mime(String name, String reported) {
        String extension = extension(name);
        String common = switch (extension) {
            case "mp4", "m4v" -> "video/mp4";
            case "mkv" -> "video/x-matroska";
            case "webm" -> "video/webm";
            case "mov" -> "video/quicktime";
            case "avi" -> "video/x-msvideo";
            case "mpg", "mpeg" -> "video/mpeg";
            case "ts", "mts", "m2ts" -> "video/mp2t";
            case "3gp", "3gpp" -> "video/3gpp";
            case "3g2" -> "video/3gpp2";
            case "ogv" -> "video/ogg";
            case "asf", "wmv" -> "video/x-ms-wmv";
            case "vob" -> "video/mpeg";
            case "mk3d" -> "video/x-matroska";
            case "mp3" -> "audio/mpeg";
            case "m4a", "m4b" -> "audio/mp4";
            case "mka" -> "audio/x-matroska";
            case "aac", "adts" -> "audio/aac";
            case "flac" -> "audio/flac";
            case "oga", "ogg", "spx" -> "audio/ogg";
            case "opus" -> "audio/ogg";
            case "wav", "wave" -> "audio/wav";
            case "amr" -> "audio/amr";
            case "awb" -> "audio/amr-wb";
            case "mid", "midi", "xmf", "mxmf", "rtttl", "rtx", "ota", "imy" -> "audio/midi";
            case "ac3" -> "audio/ac3";
            case "eac3" -> "audio/eac3";
            case "jpg", "jpeg", "jpe", "jfif" -> "image/jpeg";
            case "png", "apng" -> "image/png";
            case "bmp" -> "image/bmp";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "avif" -> "image/avif";
            case "heic" -> "image/heic";
            case "heif" -> "image/heif";
            case "pdf" -> "application/pdf";
            case "tar" -> "application/x-tar";
            case "rar", "cbr" -> "application/vnd.rar";
            case "7z", "cb7" -> "application/x-7z-compressed";
            case "gz", "tgz" -> "application/gzip";
            case "txt", "md", "log" -> "text/plain";
            default -> null;
        };
        boolean generic = reported == null || reported.isBlank() || reported.equals(UNKNOWN)
                || reported.equals("*/*") || reported.equals("application/unknown");
        if (common != null && (generic || common.startsWith("video/") && !extension.equals("ts")
                || common.startsWith("audio/") && !reported.startsWith("audio/")
                || common.startsWith("image/") && !reported.startsWith("image/"))) return common;
        if (!generic) return reported;
        String mapped = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
        return mapped == null ? UNKNOWN : mapped;
    }

    static boolean text(String name, String mime) {
        return (mime != null && mime.startsWith("text/")) || CodeSyntax.forFile(name) != CodeSyntax.Mode.NONE
                || switch (extension(name)) {
            case "txt", "md", "markdown", "json", "jsonl", "ndjson", "xml", "csv", "tsv", "log",
                    "ini", "conf", "cfg", "properties", "toml", "yaml", "yml", "srt", "ass", "ssa", "vtt",
                    "cue", "m3u", "m3u8", "pls", "lrc", "py", "kt", "kts", "java", "js", "jsx", "tsx",
                    "css", "scss", "sql", "sh", "ps1", "bat", "cmd", "c", "h", "cpp", "hpp",
                    "rs", "go", "lua", "rb", "php", "swift", "diff", "patch", "ics", "vcf" -> true;
            default -> false;
        };
    }

    static boolean ambiguousCodeVideo(String name) {
        return switch (extension(name)) { case "ts", "mts" -> true; default -> false; };
    }

    static boolean tar(String name, String mime) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".tar") || lower.endsWith(".tar.gz") || lower.endsWith(".tgz")
                || "application/x-tar".equals(mime);
    }

    static boolean zipFamily(String name) {
        return switch (extension(name)) {
            case "zip", "zipx", "cbz", "jar", "aar", "war", "ear", "xpi", "kmz" -> true;
            default -> false;
        };
    }

    static boolean rar(String name, String mime) {
        String extension = extension(name);
        return extension.equals("rar") || extension.equals("cbr")
                || "application/vnd.rar".equals(mime) || "application/x-rar-compressed".equals(mime);
    }

    static boolean sevenZip(String name, String mime) {
        String extension = extension(name);
        return extension.equals("7z") || extension.equals("cb7") || ArchiveParts.firstSevenZ(name)
                || "application/x-7z-compressed".equals(mime);
    }
}
