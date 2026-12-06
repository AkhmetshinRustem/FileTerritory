package org.fileterritory.android;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class ConversionFormats {
    enum Category { AUDIO, VIDEO, IMAGE, PDF, DOCUMENT, TABLE, NONE }
    record MediaSettings(int quality, int edge, int height, int fps, int bitrate, int sampling, int channels) {
        static final MediaSettings DEFAULT = new MediaSettings(80, 0, 0, 0, 0, 0, 0);
    }

    enum Format {
        MP3("MP3", "mp3", "audio/mpeg", Category.AUDIO, "mp3", "-c:a libmp3lame -q:a 2"),
        M4A("M4A (AAC)", "m4a", "audio/mp4", Category.AUDIO, "ipod", "-c:a aac -b:a 192k"),
        AAC("AAC", "aac", "audio/aac", Category.AUDIO, "adts", "-c:a aac -b:a 192k"),
        WAV("WAV", "wav", "audio/wav", Category.AUDIO, "wav", "-c:a pcm_s16le"),
        FLAC("FLAC", "flac", "audio/flac", Category.AUDIO, "flac", "-c:a flac"),
        OGG("OGG (Vorbis)", "ogg", "audio/ogg", Category.AUDIO, "ogg", "-c:a libvorbis -q:a 5"),
        OPUS("OPUS", "opus", "audio/ogg", Category.AUDIO, "opus", "-c:a libopus -b:a 128k"),
        AIFF("AIFF", "aiff", "audio/aiff", Category.AUDIO, "aiff", "-c:a pcm_s16be"),
        AC3("AC-3", "ac3", "audio/ac3", Category.AUDIO, "ac3", "-c:a ac3 -b:a 384k"),
        WMA("WMA", "wma", "audio/x-ms-wma", Category.AUDIO, "asf", "-c:a wmav2 -b:a 192k -ac 2"),
        AMR("AMR", "amr", "audio/amr", Category.AUDIO, "amr", "-c:a libopencore_amrnb -ar 8000 -ac 1 -b:a 12.2k"),
        MP4("MP4 (H.264)", "mp4", "video/mp4", Category.VIDEO, "mp4", "-c:v libx264 -preset veryfast -crf 22 -c:a aac -movflags +faststart"),
        HEVC("MP4 (H.265)", "mp4", "video/mp4", Category.VIDEO, "mp4", "-c:v libx265 -preset fast -crf 26 -tag:v hvc1 -c:a aac -movflags +faststart"),
        MKV("MKV", "mkv", "video/x-matroska", Category.VIDEO, "matroska", "-c:v libx264 -preset veryfast -crf 22 -c:a aac"),
        WEBM("WebM (VP9)", "webm", "video/webm", Category.VIDEO, "webm", "-c:v libvpx-vp9 -b:v 0 -crf 32 -deadline good -cpu-used 4 -c:a libopus"),
        MOV("MOV", "mov", "video/quicktime", Category.VIDEO, "mov", "-c:v libx264 -preset veryfast -crf 22 -c:a aac"),
        AVI("AVI", "avi", "video/x-msvideo", Category.VIDEO, "avi", "-c:v mpeg4 -q:v 4 -c:a libmp3lame"),
        MPEG("MPEG", "mpg", "video/mpeg", Category.VIDEO, "mpeg", "-c:v mpeg2video -r 25 -c:a mp2"),
        TS("MPEG-TS", "ts", "video/mp2t", Category.VIDEO, "mpegts", "-c:v libx264 -preset veryfast -c:a aac"),
        OGV("Ogg Video", "ogv", "video/ogg", Category.VIDEO, "ogg", "-c:v libtheora -q:v 7 -c:a libvorbis"),
        THREE_GP("3GP", "3gp", "video/3gpp", Category.VIDEO, "3gp", "-c:v mpeg4 -q:v 4 -c:a aac"),
        FLV("FLV", "flv", "video/x-flv", Category.VIDEO, "flv", "-c:v flv -c:a aac"),
        ANIMATED_GIF("GIF", "gif", "image/gif", Category.VIDEO, "gif", "-an"),
        JPEG("JPEG", "jpg", "image/jpeg", Category.IMAGE, "image2", "-c:v mjpeg -q:v 2"),
        PNG("PNG", "png", "image/png", Category.IMAGE, "image2", "-c:v png"),
        WEBP("WebP", "webp", "image/webp", Category.IMAGE, "webp", "-c:v libwebp -quality 90"),
        BMP("BMP", "bmp", "image/bmp", Category.IMAGE, "image2", "-c:v bmp"),
        TIFF("TIFF", "tiff", "image/tiff", Category.IMAGE, "image2", "-c:v tiff"),
        GIF("GIF", "gif", "image/gif", Category.IMAGE, "gif", ""),
        TGA("TGA", "tga", "image/x-tga", Category.IMAGE, "image2", "-c:v targa"),
        PPM("PPM", "ppm", "image/x-portable-pixmap", Category.IMAGE, "image2", "-c:v ppm"),
        ICO("ICO", "ico", "image/x-icon", Category.IMAGE, "ico", "-vf scale='min(256,iw)':'min(256,ih)':force_original_aspect_ratio=decrease"),
        DOCX("DOCX", "docx", DocxWriter.MIME, Category.DOCUMENT, null, ""),
        PDF("PDF", "pdf", "application/pdf", Category.DOCUMENT, null, ""),
        TXT("TXT", "txt", "text/plain", Category.DOCUMENT, null, ""),
        HTML("HTML", "html", "text/html", Category.DOCUMENT, null, ""),
        MD("Markdown", "md", "text/markdown", Category.DOCUMENT, null, ""),
        CSV("CSV", "csv", "text/csv", Category.TABLE, null, ""),
        TSV("TSV", "tsv", "text/tab-separated-values", Category.TABLE, null, ""),
        JSON("JSON", "json", "application/json", Category.TABLE, null, ""),
        PDF_PNG("PNG → ZIP", "zip", "application/zip", Category.PDF, null, ""),
        PDF_JPEG("JPEG → ZIP", "zip", "application/zip", Category.PDF, null, "");

        final String label, extension, mime, muxer, codec;
        final Category category;
        Format(String label, String extension, String mime, Category category, String muxer, String codec) {
            this.label = label;
            this.extension = extension;
            this.mime = mime;
            this.category = category;
            this.muxer = muxer;
            this.codec = codec;
        }
    }

    private static final Set<String> AUDIO = Set.of("mp3", "m4a", "aac", "wav", "wave", "flac", "ogg", "oga", "opus", "aif", "aiff", "ac3", "eac3", "wma", "amr", "awb", "ape", "alac", "wv", "au", "mp2", "mka", "spx", "adts", "caf");
    private static final Set<String> VIDEO = Set.of("mp4", "m4v", "mov", "mkv", "webm", "avi", "mpeg", "mpg", "ts", "mts", "m2ts", "3gp", "3g2", "wmv", "asf", "flv", "f4v", "ogv", "vob", "rm", "rmvb", "nut");
    private static final Set<String> IMAGE = Set.of("jpg", "jpeg", "jfif", "png", "apng", "webp", "bmp", "gif", "avif", "heic", "heif", "tif", "tiff", "tga", "ppm", "pgm", "pbm", "ico", "exr", "psd", "jp2", "j2k", "qoi", "dpx", "dib", "pnm");
    private static final Set<String> OFFICE = Set.of("doc", "docx", "odt", "ppt", "pptx", "odp", "xls", "xlsx", "ods", "rtf", "fb2");

    static boolean office(String extension) { return OFFICE.contains(extension); }

    static Category classify(String extension, String mime) {
        if (extension.equals("pdf") || "application/pdf".equals(mime)) return Category.PDF;
        if (extension.equals("csv") || extension.equals("tsv")) return Category.TABLE;
        if (extension.equals("svg") || office(extension)) return Category.DOCUMENT;
        if (IMAGE.contains(extension) || mime.startsWith("image/")) return Category.IMAGE;
        if (AUDIO.contains(extension) || mime.startsWith("audio/")) return Category.AUDIO;
        if (VIDEO.contains(extension) || mime.startsWith("video/")) return Category.VIDEO;
        return mime.startsWith("text/") || mime.equals("application/json") || mime.equals("application/xml") ? Category.DOCUMENT : Category.NONE;
    }

    static List<Format> outputs(Category source, String extension) {
        var formats = new ArrayList<Format>();
        for (var format : Format.values()) {
            boolean supported = switch (source) {
                case AUDIO -> format.category == Category.AUDIO;
                case VIDEO -> format.category == Category.VIDEO || format.category == Category.AUDIO || format == Format.JPEG || format == Format.PNG;
                case IMAGE -> format.category == Category.IMAGE || format == Format.PDF || format == Format.DOCX || format == Format.TXT;
                case PDF -> format.category == Category.PDF || format == Format.DOCX || format == Format.TXT;
                case DOCUMENT -> format.category == Category.DOCUMENT;
                case TABLE -> format.category == Category.TABLE || format.category == Category.DOCUMENT;
                case NONE -> false;
            };
            if (supported && (!format.extension.equalsIgnoreCase(extension) || format.muxer != null)) formats.add(format);
        }
        return formats;
    }

    static String[] mediaArguments(Format format, String source, String destination, MediaSettings settings) {
        // Only self-contained demuxers may access the private staging directory.
        String demuxers = "aac,ac3,aiff,amr,ape,asf,au,avi,bmp_pipe,caf,dpx_pipe,eac3,exr_pipe,flac,flv,gif,ico,image2,j2k_pipe,jpeg_pipe,m4v,matroska,mov,mp3,mpeg,mpegts,mpegvideo,nut,ogg,pbm_pipe,pgm_pipe,png_pipe,ppm_pipe,psd_pipe,qoi_pipe,rm,tiff_pipe,wav,webp_pipe,wv";
        var args = new ArrayList<>(List.of("-nostdin", "-hide_banner", "-loglevel", "quiet", "-y", "-protocol_whitelist", "file,pipe",
                "-format_whitelist", demuxers, "-i", source, "-map_metadata", "-1", "-map_chapters", "-1", "-sn", "-dn"));
        switch (format.category) {
            case AUDIO -> args.addAll(List.of("-map", "0:a:0", "-vn"));
            case VIDEO -> {
                args.addAll(List.of("-map", "0:V:0"));
                if (format != Format.ANIMATED_GIF) {
                    String height = settings.height() == 0 ? "ceil(ih/2)*2" : "min(ceil(ih/2)*2," + settings.height() + ")";
                    args.addAll(List.of("-map", "0:a:0?", "-vf", "scale=-2:'" + height + "'", "-pix_fmt", "yuv420p"));
                }
            }
            case IMAGE -> args.addAll(List.of("-map", "0:v:0", "-an", "-frames:v", "1"));
            default -> throw new IllegalArgumentException("Expected media output");
        }
        if (!format.codec.isEmpty()) args.addAll(List.of(format.codec.split(" ")));
        if (format.category == Category.VIDEO) {
            if (format == Format.ANIMATED_GIF) {
                int fps = settings.fps() == 0 ? 12 : settings.fps();
                int height = settings.height() == 0 ? 480 : settings.height();
                args.addAll(List.of("-vf", "fps=" + fps + ",scale=-1:'min(" + height + ",ih)':flags=lanczos"));
            } else {
                if (settings.fps() != 0 && format != Format.MPEG) args.addAll(List.of("-r", Integer.toString(settings.fps())));
                if (format.codec.contains("-crf")) {
                    int crf = 42 - settings.quality() / 4 + (format == Format.WEBM ? 8 : format == Format.HEVC ? 4 : 0);
                    args.addAll(List.of("-crf", Integer.toString(crf)));
                } else if (format == Format.AVI || format == Format.THREE_GP || format == Format.MPEG || format == Format.FLV) {
                    args.addAll(List.of("-q:v", Integer.toString(15 - settings.quality() / 8)));
                } else if (format == Format.OGV) args.addAll(List.of("-q:v", Integer.toString(settings.quality() / 10)));
            }
        }
        if (format.category == Category.AUDIO && format != Format.AMR
                || format.category == Category.VIDEO && format != Format.ANIMATED_GIF) {
            if (settings.sampling() != 0) args.addAll(List.of("-ar", Integer.toString(settings.sampling())));
            if (settings.channels() != 0) args.addAll(List.of("-ac", Integer.toString(settings.channels())));
            if (settings.bitrate() != 0 && format != Format.WAV && format != Format.AIFF && format != Format.FLAC) {
                while (args.contains("-q:a")) {
                    int variable = args.indexOf("-q:a");
                    args.subList(variable, variable + 2).clear();
                }
                args.addAll(List.of("-b:a", settings.bitrate() + "k"));
            }
        }
        if (format.category == Category.IMAGE) {
            if (settings.edge() != 0 && format != Format.ICO) {
                String edge = Integer.toString(settings.edge());
                args.addAll(List.of("-vf", "scale='min(" + edge + ",iw)':'min(" + edge + ",ih)':force_original_aspect_ratio=decrease"));
            }
            if (format == Format.JPEG) args.addAll(List.of("-q:v", Integer.toString(30 - settings.quality() * 28 / 100)));
            if (format == Format.WEBP) args.addAll(List.of("-quality", Integer.toString(settings.quality())));
            if ("image2".equals(format.muxer)) args.addAll(List.of("-update", "1"));
        }
        args.addAll(List.of("-f", format.muxer, "-fs", "2147483648", destination));
        return args.toArray(String[]::new);
    }

    private ConversionFormats() {}
}
