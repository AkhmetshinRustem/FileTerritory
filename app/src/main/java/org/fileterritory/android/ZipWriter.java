package org.fileterritory.android;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class ZipWriter {
    interface Source {
        InputStream open() throws IOException;
    }

    record Item(String name, long modified, Source source) {}

    static void validate(List<Item> items, BooleanSupplier cancelled) throws IOException {
        HashSet<String> names = new HashSet<>();
        for (Item item : items) {
            checkCancelled(cancelled);
            boolean directory = item.source() == null;
            String path = item.name();
            if (directory != path.endsWith("/")) throw new IOException("Invalid archive item");
            String key = directory ? path.substring(0, path.length() - 1) : path;
            if (!validPath(key) || !names.add(key.toLowerCase(Locale.ROOT))) {
                throw new IOException("Unsafe or duplicate ZIP entry");
            }
        }
    }

    static void write(OutputStream destination, List<Item> items, BooleanSupplier cancelled) throws IOException {
        validate(items, cancelled);
        byte[] buffer = new byte[65536];
        try (ZipOutputStream zip = new ZipOutputStream(new java.io.FilterOutputStream(destination) {
            @Override public void write(byte[] bytes, int offset, int count) throws IOException {
                out.write(bytes, offset, count);
            }

            @Override public void close() throws IOException {
                flush();
            }
        })) {
            for (Item item : items) {
                checkCancelled(cancelled);
                ZipEntry entry = new ZipEntry(item.name());
                if (item.modified() > 0) entry.setTime(item.modified());
                if (item.source() == null) {
                    zip.putNextEntry(entry);
                    zip.closeEntry();
                    continue;
                }
                try (InputStream input = item.source().open()) {
                    if (input == null) throw new IOException("Cannot open ZIP source");
                    zip.putNextEntry(entry);
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkCancelled(cancelled);
                        zip.write(buffer, 0, count);
                    }
                    zip.closeEntry();
                }
            }
            checkCancelled(cancelled);
            zip.finish();
        } finally {
            java.util.Arrays.fill(buffer, (byte) 0);
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
    }

    private static boolean validPath(String path) {
        if (path.length() > 4096) return false;
        for (String component : path.split("/", -1)) {
            if (!validName(component)) return false;
        }
        return true;
    }

    static boolean validName(String name) {
        return !name.isBlank() && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0 && name.indexOf(':') < 0
                && name.chars().noneMatch(Character::isISOControl);
    }

    private ZipWriter() {}
}


