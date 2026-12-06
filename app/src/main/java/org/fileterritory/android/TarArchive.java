package org.fileterritory.android;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;

/** Sequential reader for USTAR, GNU long names and per-entry PAX paths. */
final class TarArchive {
    private static final int BLOCK = 512;
    private static final int MAX_RECORDS = 20_000;
    private static final long MAX_BYTES = 16L << 30;
    static int scan(InputStream stream, BooleanSupplier cancelled, StreamArchive.Visitor visitor) throws IOException {
        BufferedInputStream raw = new BufferedInputStream(stream, 32 * 1024);
        raw.mark(2);
        boolean gzip = raw.read() == 0x1f && raw.read() == 0x8b;
        raw.reset();
        try (InputStream input = gzip ? new GZIPInputStream(raw, 32 * 1024) : raw) {
            return scanBlocks(input, cancelled, visitor);
        }
    }

    private static int scanBlocks(InputStream input, BooleanSupplier cancelled, StreamArchive.Visitor visitor) throws IOException {
        byte[] header = new byte[BLOCK];
        long total = 0;
        int skipped = 0, records = 0;
        String nextName = null;
        Long nextSize = null;
        boolean sparse = false;
        for (;;) {
            checkCancelled(cancelled);
            readFully(input, header);
            if (zeroes(header, BLOCK)) {
                readFully(input, header);
                if (!zeroes(header, BLOCK)) throw new IOException("Missing TAR terminator");
                verifyPadding(input, header, cancelled);
                return skipped;
            }
            if (++records > MAX_RECORDS || !validChecksum(header)) throw new IOException("Invalid TAR header");
            long size = number(header, 124, 12);
            byte type = header[156];
            if (type == 'L' || type == 'K' || type == 'x' || type == 'g') {
                if (size > 64 * 1024) throw new IOException("TAR metadata too large");
                byte[] metadata = new byte[(int) size];
                try {
                    readFully(input, metadata);
                    if (type == 'L') {
                        nextName = field(metadata, 0, metadata.length);
                    } else if (type == 'x' || type == 'g') {
                        Pax pax = parsePax(metadata);
                        if (type == 'g' && (pax.name != null || pax.size != null || pax.sparse))
                            throw new IOException("Unsupported global TAR metadata");
                        if (type == 'x') {
                            if (pax.name != null) nextName = pax.name;
                            if (pax.size != null) nextSize = pax.size;
                            sparse |= pax.sparse;
                        }
                    }
                } finally {
                    Arrays.fill(metadata, (byte) 0);
                }
            } else {
                String name = nextName == null ? path(header) : nextName;
                if (nextSize != null) size = nextSize;
                nextName = null;
                nextSize = null;
                if (size < 0 || size > MAX_BYTES - total) throw new IOException("TAR output limit");
                total += size;
                boolean directory = type == '5';
                boolean regular = !sparse && (type == 0 || type == '0');
                sparse = false;
                while (name.startsWith("./")) name = name.substring(2);
                if (directory && (name.equals(".") || name.isEmpty())) {
                    skip(input, size, cancelled);
                } else if ((!regular && !directory) || (regular && name.endsWith("/")) || !StreamArchive.validPath(name)) {
                    skipped++;
                    skip(input, size, cancelled);
                } else {
                    if (directory && !name.endsWith("/")) name += "/";
                    long seconds = number(header, 136, 12);
                    long millis = seconds > Long.MAX_VALUE / 1000 ? -1 : seconds * 1000;
                    Member contents = new Member(input, size, cancelled);
                    visitor.visit(new StreamArchive.Entry(name, directory ? 0 : size, millis, directory), contents);
                    skip(input, contents.remaining, cancelled);
                }
            }
            skip(input, (BLOCK - size % BLOCK) % BLOCK, cancelled);
        }
    }

    private static String path(byte[] header) {
        String name = field(header, 0, 100);
        String prefix = header[262] == 0 && field(header, 257, 5).equals("ustar") ? field(header, 345, 155) : "";
        return prefix.isEmpty() ? name : prefix + "/" + name;
    }

    private record Pax(String name, Long size, boolean sparse) {}

    private static Pax parsePax(byte[] data) throws IOException {
        int offset = 0;
        String name = null;
        Long size = null;
        boolean sparse = false;
        while (offset < data.length) {
            int separator = offset;
            while (separator < data.length && data[separator] >= '0' && data[separator] <= '9') separator++;
            if (separator == offset || separator == data.length || data[separator] != ' ')
                throw new IOException("Invalid TAR metadata");
            long length = decimal(data, offset, separator);
            if (length <= separator - offset + 2 || length > data.length - offset)
                throw new IOException("Invalid TAR metadata length");
            int end = offset + (int) length;
            int equals = separator + 1;
            while (equals < end && data[equals] != '=') equals++;
            if (equals >= end - 1 || data[end - 1] != '\n') throw new IOException("Malformed TAR metadata");
            String key = new String(data, separator + 1, equals - separator - 1, StandardCharsets.UTF_8);
            if (key.equals("path")) {
                name = new String(data, equals + 1, end - equals - 2, StandardCharsets.UTF_8);
            } else if (key.equals("size")) {
                size = decimal(data, equals + 1, end - 1);
            } else if (key.startsWith("GNU.sparse.") || key.equals("SCHILY.realsize")) {
                sparse = true;
            }
            offset = end;
        }
        return new Pax(name, size, sparse);
    }

    private static long decimal(byte[] data, int start, int end) throws IOException {
        if (start == end) throw new IOException("Empty TAR field");
        long value = 0;
        for (int i = start; i < end; i++) {
            int digit = data[i] - '0';
            if (digit < 0 || digit > 9 || value > (Long.MAX_VALUE - digit) / 10)
                throw new IOException("Invalid TAR number");
            value = 10 * value + digit;
        }
        return value;
    }

    private static long number(byte[] data, int start, int count) throws IOException {
        long result = 0;
        int end = start + count;
        if (data[start] == (byte) 0x80) {
            for (int i = start + 1; i < end; i++) {
                if (result > Long.MAX_VALUE >>> 8) throw new IOException("TAR number overflow");
                result = (result << 8) | (data[i] & 255);
            }
            return result;
        }
        while (start < end && data[start] == ' ') start++;
        while (start < end && data[start] >= '0' && data[start] <= '7') {
            if (result > Long.MAX_VALUE >>> 3) throw new IOException("TAR number overflow");
            result = (result << 3) | (data[start++] - '0');
        }
        while (start < end && (data[start] == ' ' || data[start] == 0)) start++;
        if (start != end) throw new IOException("Malformed TAR number");
        return result;
    }

    private static boolean validChecksum(byte[] header) throws IOException {
        int unsigned = 0, signed = 0;
        for (int i = 0; i < BLOCK; i++) {
            int value = i >= 148 && i < 156 ? 32 : header[i];
            signed += value;
            unsigned += value & 255;
        }
        long expected = number(header, 148, 8);
        return expected == unsigned || expected == signed;
    }

    private static String field(byte[] data, int start, int count) {
        int end = start;
        while (end < start + count && data[end] != 0) end++;
        return new String(data, start, end - start, StandardCharsets.UTF_8);
    }

    private static void verifyPadding(InputStream input, byte[] buffer, BooleanSupplier cancelled) throws IOException {
        int count, total = 0;
        while ((count = input.read(buffer)) >= 0) {
            checkCancelled(cancelled);
            total += count;
            if (total > 1024 * 1024 || !zeroes(buffer, count)) throw new IOException("Malformed TAR padding");
        }
    }

    private static boolean zeroes(byte[] bytes, int count) {
        for (int i = 0; i < count; i++) if (bytes[i] != 0) return false;
        return true;
    }

    private static void readFully(InputStream input, byte[] bytes) throws IOException {
        if (input.readNBytes(bytes, 0, bytes.length) != bytes.length) throw new EOFException("Truncated TAR");
    }

    private static void skip(InputStream input, long count, BooleanSupplier cancelled) throws IOException {
        while (count > 0) {
            checkCancelled(cancelled);
            long skipped = input.skip(Math.min(1 << 20, count));
            if (skipped == 0) {
                if (input.read() < 0) throw new EOFException("Truncated TAR member");
                skipped = 1;
            }
            count -= skipped;
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
    }

    private static final class Member extends FilterInputStream {
        private long remaining;
        private final BooleanSupplier cancelled;

        Member(InputStream input, long size, BooleanSupplier cancelled) {
            super(input);
            remaining = size;
            this.cancelled = cancelled;
        }

        @Override public int read() throws IOException {
            if (remaining == 0) return -1;
            checkCancelled(cancelled);
            int value = in.read();
            if (value == -1) throw new EOFException("Truncated TAR member");
            remaining--;
            return value;
        }

        @Override public int read(byte[] bytes, int offset, int count) throws IOException {
            java.util.Objects.checkFromIndexSize(offset, count, bytes.length);
            if (count == 0) return 0;
            if (remaining == 0) return -1;
            checkCancelled(cancelled);
            int read = in.read(bytes, offset, (int) Math.min(count, remaining));
            if (read == -1) throw new EOFException("Truncated TAR member");
            remaining -= read;
            return read;
        }

        @Override public long skip(long count) throws IOException {
            long skipped = Math.min(Math.max(0, count), remaining);
            TarArchive.skip(in, skipped, cancelled);
            remaining -= skipped;
            return skipped;
        }
    }

    private TarArchive() {}
}
