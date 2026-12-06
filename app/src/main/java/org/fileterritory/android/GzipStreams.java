package org.fileterritory.android;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

final class GzipStreams {
    static final long MAX_EXPANDED = 4L * 1024 * 1024 * 1024;

    static void transfer(InputStream source, OutputStream target, boolean compress, long maximum) throws IOException {
        if (compress) {
            try (GZIPOutputStream gzip = new GZIPOutputStream(new FilterOutputStream(target) {
                @Override public void write(byte[] data, int offset, int count) throws IOException { out.write(data, offset, count); }
                @Override public void close() throws IOException { flush(); }
            })) {
                copy(source, gzip, maximum);
                gzip.finish();
            }
        } else {
            try (GZIPInputStream gzip = new GZIPInputStream(new FilterInputStream(source) {
                @Override public void close() {}
            })) {
                copy(gzip, target, maximum);
            }
        }
    }

    private static void copy(InputStream input, OutputStream output, long limit) throws IOException {
        byte[] buffer = new byte[65536];
        try {
            int count;
            long written = 0;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted() || count > limit - written) {
                    throw new IOException("GZIP transfer interrupted or too large");
                }
                output.write(buffer, 0, count);
                written += count;
            }
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private GzipStreams() {}
}
