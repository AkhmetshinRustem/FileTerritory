package org.fileterritory.android;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPOutputStream;

final class TarWriter {
    record Item(String path, long modified, long size, ZipWriter.Source source) {}

    static void write(OutputStream output, List<Item> items, boolean gzip, BooleanSupplier cancelled)
            throws IOException {
        if (gzip) {
            var destination = new FilterOutputStream(output) {
                @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                    out.write(bytes, offset, length);
                }
                @Override public void close() throws IOException { flush(); }
            };
            try (var compressed = new GZIPOutputStream(destination, 32 * 1024)) {
                writeEntries(compressed, items, cancelled);
            }
        } else {
            writeEntries(output, items, cancelled);
        }
    }

    private static void writeEntries(OutputStream output, List<Item> items, BooleanSupplier cancelled) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        byte[] zeroes = new byte[1024];
        var paths = new HashSet<String>();
        long total = 0;
        int headers = 0;
        try {
            for (Item item : items) {
                checkCancelled(cancelled);
                boolean directory = item.source() == null;
                String path = item.path();
                String name = directory && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
                if (directory != path.endsWith("/") || name.length() > 4096
                        || !paths.add(name.toLowerCase(Locale.ROOT)) || item.size() < 0 || item.size() > (16L << 30) - total) {
                    throw new IOException("Invalid TAR member");
                }
                for (String part : name.split("/", -1)) {
                    if (!ZipWriter.validName(part)) throw new IOException("Unsafe TAR path");
                }
                total += item.size();
                byte[] encoded = path.getBytes(StandardCharsets.UTF_8);
                if ((headers += encoded.length > 100 ? 2 : 1) > 20_000) throw new IOException("Too many TAR headers");
                if (encoded.length > 100) {
                    byte[] extended = paxPath(encoded);
                    output.write(header("PaxHeader", extended.length, item.modified(), 'x'));
                    output.write(extended);
                    output.write(zeroes, 0, padding(extended.length));
                    path = "PaxMember";
                }
                output.write(header(path, item.size(), item.modified(), directory ? '5' : '0'));
                if (directory) continue;
                try (InputStream input = item.source().open()) {
                    if (input == null) throw new IOException("Missing TAR source");
                    long remaining = item.size();
                    while (remaining > 0) {
                        checkCancelled(cancelled);
                        int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (count < 1) throw new IOException("Source became shorter");
                        remaining -= count;
                        output.write(buffer, 0, count);
                    }
                    checkCancelled(cancelled);
                    if (input.read() != -1) throw new IOException("Source became longer");
                }
                output.write(zeroes, 0, padding(item.size()));
            }
            checkCancelled(cancelled);
            output.write(zeroes);
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private static byte[] paxPath(byte[] name) {
        int payload = name.length + 7;
        int size = payload + Integer.toString(payload).length();
        size = payload + Integer.toString(size).length();
        byte[] result = new byte[size];
        byte[] prefix = (size + " path=").getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(prefix, 0, result, 0, prefix.length);
        System.arraycopy(name, 0, result, prefix.length, name.length);
        result[size - 1] = '\n';
        return result;
    }

    private static int padding(long length) { return (int) ((512 - length % 512) % 512); }

    private static byte[] header(String path, long size, long modified, int type) {
        byte[] header = new byte[512];
        put(header, 0, path);
        number(header, 100, 8, type == '5' ? 0755 : 0644);
        number(header, 108, 8, 0);
        number(header, 116, 8, 0);
        number(header, 124, 12, size);
        number(header, 136, 12, Math.max(0, modified / 1000));
        Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = (byte) type;
        put(header, 257, "ustar");
        put(header, 263, "00");
        int sum = 0;
        for (byte value : header) sum += value & 255;
        number(header, 148, 7, sum);
        return header;
    }

    private static void number(byte[] header, int offset, int width, long value) {
        String octal = Long.toOctalString(value);
        if (octal.length() < width) {
            Arrays.fill(header, offset, offset + width - 1, (byte) '0');
            put(header, offset + width - 1 - octal.length(), octal);
        } else {
            for (int i = offset + width - 1; i > offset; i--) {
                header[i] = (byte) value;
                value >>>= 8;
            }
            header[offset] = (byte) 0x80;
        }
    }

    private static void put(byte[] header, int offset, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, header, offset, bytes.length);
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
    }

    private TarWriter() {}
}
