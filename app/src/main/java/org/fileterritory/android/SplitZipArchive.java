package org.fileterritory.android;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.SeekableByteChannel;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

final class SplitZipArchive {
    static int scan(SeekableByteChannel input, BooleanSupplier cancelled, StreamArchive.Visitor visitor) throws IOException {
        try (ZipFile zip = ZipFile.builder().setSeekableByteChannel(input).setMaxNumberOfDisks(ArchiveParts.LIMIT).get()) {
            var members = zip.getEntries();
            int count = 0, skipped = 0;
            long total = 0;
            while (members.hasMoreElements()) {
                RemoteStorage.checkCancelled(cancelled);
                if (++count > ZipExtraction.ENTRY_LIMIT) throw new IOException("ZIP volume entry limit");
                ZipArchiveEntry entry = members.nextElement();
                if (entry.getGeneralPurposeBit().usesEncryption()) throw new IOException("Encrypted split ZIP is unsupported");
                if (!StreamArchive.validPath(entry.getName()) || entry.isUnixSymlink()) { skipped++; continue; }
                long size = entry.isDirectory() ? 0 : entry.getSize();
                if (size < 0 || size > ZipExtraction.FILE_LIMIT || size > ZipExtraction.TOTAL_LIMIT - total) {
                    throw new IOException("ZIP volume size limit");
                }
                total += size;
                try (var content = new Content(zip, entry, cancelled)) {
                    visitor.visit(new StreamArchive.Entry(entry.getName(), size, entry.getTime(), entry.isDirectory()), content);
                }
            }
            return skipped;
        }
    }

    private static final class Content extends InputStream {
        private final ZipFile zip;
        private final ZipArchiveEntry entry;
        private final BooleanSupplier cancelled;
        private final CRC32 crc = new CRC32();
        private final byte[] one = new byte[1];
        private InputStream decoded;
        private long remaining;

        Content(ZipFile zip, ZipArchiveEntry entry, BooleanSupplier cancelled) {
            this.zip = zip;
            this.entry = entry;
            this.cancelled = cancelled;
            remaining = entry.getSize();
        }

        @Override public int read() throws IOException { return read(one, 0, 1) < 0 ? -1 : one[0] & 255; }

        @Override public int read(byte[] data, int offset, int length) throws IOException {
            java.util.Objects.checkFromIndexSize(offset, length, data.length);
            if (length == 0) return 0;
            if (entry.isDirectory()) return -1;
            RemoteStorage.checkCancelled(cancelled);
            if (decoded == null) {
                if (!zip.canReadEntryData(entry)) throw new IOException("Unsupported split ZIP compression");
                decoded = zip.getInputStream(entry);
                if (decoded == null) throw new IOException("Missing split ZIP contents");
            }
            if (remaining == 0) {
                if (decoded.read() != -1 || crc.getValue() != entry.getCrc()) throw new IOException("Invalid split ZIP checksum or length");
                return -1;
            }
            int count = decoded.read(data, offset, (int) Math.min(remaining, length));
            if (count <= 0) throw new IOException("Truncated split ZIP member");
            remaining -= count;
            crc.update(data, offset, count);
            return count;
        }

        @Override public void close() throws IOException {
            if (decoded != null) {
                try { if (remaining == 0) read(); }
                finally { decoded.close(); }
            }
        }
    }

    private SplitZipArchive() {}
}
