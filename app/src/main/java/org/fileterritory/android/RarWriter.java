package org.fileterritory.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.channels.SeekableByteChannel;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;

/** Writes uncompressed RAR5 blocks using the format described by RARLAB's technical note. */
final class RarWriter {
    private final SeekableByteChannel output;
    private final byte[] buffer = new byte[64 * 1024];

    RarWriter(SeekableByteChannel output) throws IOException {
        this.output = output;
        write(new byte[]{'R', 'a', 'r', '!', 0x1a, 7, 1, 0});
        block(new byte[]{1, 0, 0});
    }

    void put(StreamArchive.Entry entry, InputStream input, BooleanSupplier cancelled) throws IOException {
        long size = entry.size();
        if (size < 0 || !StreamArchive.validPath(entry.name())) throw new IOException("Invalid RAR member");
        String path = entry.directory() && entry.name().endsWith("/")
                ? entry.name().substring(0, entry.name().length() - 1) : entry.name();
        byte[] name = path.getBytes(StandardCharsets.UTF_8);
        long start = output.position();
        block(fileHeader(entry, name, 0));
        if (entry.directory()) return;

        CRC32 checksum = new CRC32();
        for (long remaining = size; remaining > 0;) {
            RemoteStorage.checkCancelled(cancelled);
            int count = input.read(buffer, 0, (int) Math.min(remaining, buffer.length));
            if (count < 1) throw new IOException("RAR source became shorter");
            checksum.update(buffer, 0, count);
            write(ByteBuffer.wrap(buffer, 0, count));
            remaining -= count;
        }
        RemoteStorage.checkCancelled(cancelled);
        if (input.read() != -1) throw new IOException("RAR source became longer");
        long end = output.position();
        output.position(start);
        block(fileHeader(entry, name, checksum.getValue()));
        output.position(end);
    }

    void finish() throws IOException { block(new byte[]{5, 0, 0}); }

    private static byte[] fileHeader(StreamArchive.Entry entry, byte[] name, long checksum) {
        var header = new ByteArrayOutputStream(name.length + 32);
        boolean folder = entry.directory();
        long seconds = entry.modified() / 1000;
        boolean hasTime = entry.modified() >= 0 && seconds <= 0xffff_ffffL;
        vint(header, 2);
        vint(header, folder ? 0 : 2);
        if (!folder) vint(header, entry.size());
        vint(header, (folder ? 1 : 4) | (hasTime ? 2 : 0));
        vint(header, folder ? 0 : entry.size());
        vint(header, folder ? 040755 : 0100644);
        if (hasTime) word(header, seconds);
        if (!folder) word(header, checksum);
        vint(header, 0); // Store without compression.
        vint(header, 1); // Unix attributes.
        vint(header, name.length);
        header.writeBytes(name);
        return header.toByteArray();
    }

    private void block(byte[] fields) throws IOException {
        var payload = new ByteArrayOutputStream(fields.length + 3);
        vint(payload, fields.length);
        payload.writeBytes(fields);
        byte[] checked = payload.toByteArray();
        CRC32 crc = new CRC32();
        crc.update(checked);
        var prefix = new ByteArrayOutputStream(4);
        word(prefix, crc.getValue());
        write(prefix.toByteArray());
        write(checked);
    }

    private void write(byte[] bytes) throws IOException { write(ByteBuffer.wrap(bytes)); }

    private void write(ByteBuffer bytes) throws IOException {
        while (bytes.hasRemaining()) if (output.write(bytes) <= 0) throw new IOException("Cannot write RAR block");
    }

    private static void word(ByteArrayOutputStream out, long value) {
        for (int i = 0; i < 4; i++) out.write((int) (value >>> (8 * i)) & 0xff);
    }

    private static void vint(ByteArrayOutputStream out, long value) {
        while (value >= 128) {
            out.write((int) value & 127 | 128);
            value >>>= 7;
        }
        out.write((int) value);
    }
}
