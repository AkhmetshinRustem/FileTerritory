package org.fileterritory.android;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;

/** Limited in-memory previews for files in an encrypted volume. */
final class ContainerPreview {
    enum Kind {
        TEXT(512 * 1024), IMAGE(8 * 1024 * 1024);

        final int limit;

        Kind(int limit) {
            this.limit = limit;
        }
    }

    record Content(String text, Bitmap image) {}

    static String mime(String name) {
        String mime = FileTypes.mime(name, null);
        return "application/octet-stream".equals(mime) ? null : mime;
    }

    static Kind kind(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0) return null;
        String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        String mime = mime(name);
        if (mime != null && mime.startsWith("image/")) return Kind.IMAGE;
        if (FileTypes.text(name, java.util.Objects.toString(mime, ""))) return Kind.TEXT;
        return switch (extension) {
            case "txt", "md", "json", "xml", "csv", "log", "ini", "conf", "yaml", "yml" -> Kind.TEXT;
            default -> null;
        };
    }

    static Content read(ContainerHeader.Session session, FatRoot.Entry entry, Kind kind)
            throws IOException, java.security.GeneralSecurityException {
        byte[] bytes = session.readFile(entry, kind.limit);
        try {
            if (kind == Kind.TEXT) {
                String text = TextEncoding.detect(bytes).decode(bytes);
                return new Content(text, null);
            }
            return new Content(null, decodeImage(bytes, 1600));
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static Bitmap decodeImage(byte[] bytes, int edge) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        int longest = Math.max(options.outWidth, options.outHeight);
        if (options.outWidth < 1 || options.outHeight < 1 || longest > 32768) {
            throw new IOException("Unsupported image dimensions");
        }
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (longest / options.inSampleSize > edge) options.inSampleSize *= 2;
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null) throw new IOException("Unsupported image");
        return bitmap;
    }

    private ContainerPreview() {}
}


