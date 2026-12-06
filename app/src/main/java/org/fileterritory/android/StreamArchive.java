package org.fileterritory.android;

import java.io.IOException;
import java.io.InputStream;

final class StreamArchive {
    record Entry(String name, long size, long modified, boolean directory) {}

    interface Visitor {
        void visit(Entry entry, InputStream contents) throws IOException;
    }

    static boolean validPath(String path) {
        if (path == null || path.isEmpty() || path.length() > 4096) return false;
        String name = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        String[] parts = name.split("/", -1);
        if (parts.length > 64) return false;
        for (String part : parts) if (!ZipWriter.validName(part)) return false;
        return true;
    }

    private StreamArchive() {}
}
