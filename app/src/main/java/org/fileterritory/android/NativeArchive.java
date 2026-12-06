package org.fileterritory.android;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import me.zhanghai.android.libarchive.Archive;
import me.zhanghai.android.libarchive.ArchiveEntry;

final class NativeArchive {
    private static final int MAX_RECORDS = 20_000;
    private static final long MAX_SIZE = 16L << 30;
    static final class RarPasswordUnsupported extends IOException {}

    static int scanRar(int fd, BooleanSupplier cancelled, StreamArchive.Visitor visitor) throws IOException {
        return scan(fd, null, false, null, false, cancelled, visitor);
    }

    static int scanRarVolumes(List<Integer> descriptors, BooleanSupplier cancelled, StreamArchive.Visitor visitor) throws IOException {
        byte[][] paths = descriptors.stream().map(fd -> ascii("/proc/self/fd/" + fd)).toArray(byte[][]::new);
        return scan(-1, paths, false, null, false, cancelled, visitor);
    }

    static int scanZip(int fd, char[] password, boolean probePassword, BooleanSupplier cancelled,
            StreamArchive.Visitor visitor) throws IOException {
        return scan(fd, null, true, password, probePassword, cancelled, visitor);
    }

    private static int scan(int fd, byte[][] volumes, boolean zip, char[] password, boolean probePassword, BooleanSupplier cancelled,
            StreamArchive.Visitor visitor) throws IOException {
        try {
            long archive = Archive.readNew();
            try {
                Archive.setCharset(archive, "UTF-8".getBytes(StandardCharsets.US_ASCII));
                Archive.readSupportFilterNone(archive);
                if (zip) {
                    Archive.readSupportFormatZipSeekable(archive);
                    if (password != null) setPassword(archive, password, false);
                } else {
                    Archive.readSupportFormatRar(archive);
                    Archive.readSupportFormatRar5(archive);
                }
                if (volumes == null) Archive.readOpenFd(archive, fd, 32 * 1024L);
                else Archive.readOpenFileNames(archive, volumes, 32 * 1024L);
                return readEntries(archive, zip, probePassword, cancelled, visitor);
            } finally {
                Archive.readFree(archive);
            }
        } catch (LinkageError unavailable) {
            throw new IOException("Native archive decoder unavailable", unavailable);
        }
    }

    private static void setPassword(long archive, char[] password, boolean writing) throws IOException {
        ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
        byte[] bytes = new byte[encoded.remaining()];
        try {
            encoded.get(bytes);
            if (writing) Archive.writeSetPassphrase(archive, bytes);
            else Archive.readAddPassphrase(archive, bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
            encoded.clear();
            while (encoded.hasRemaining()) encoded.put((byte) 0);
        }
    }

    static void writeProtectedZip(int fd, List<TarWriter.Item> items, char[] password, BooleanSupplier cancelled)
            throws IOException {
        if (password == null || password.length == 0) throw new IOException("ZIP password required");
        ZipWriter.validate(items.stream().map(item -> new ZipWriter.Item(item.path(), item.modified(), item.source()))
                .toList(), cancelled);
        byte[] buffer = new byte[65536];
        try {
            long archive = Archive.writeNew();
            try {
                Archive.setCharset(archive, ascii("UTF-8"));
                Archive.writeSetFormatZip(archive);
                Archive.writeSetFormatOption(archive, ascii("zip"), ascii("encryption"), ascii("aes256"));
                setPassword(archive, password, true);
                Archive.writeOpenFd(archive, fd);
                for (TarWriter.Item item : items) {
                    checkCancelled(cancelled);
                    writeZipEntry(archive, item, buffer, cancelled);
                }
                checkCancelled(cancelled);
                Archive.writeClose(archive);
            } finally {
                Archive.writeFree(archive);
            }
        } catch (LinkageError unavailable) {
            throw new IOException("Native ZIP writer unavailable", unavailable);
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }

    private static void writeZipEntry(long archive, TarWriter.Item item, byte[] buffer, BooleanSupplier cancelled)
            throws IOException {
        long header = ArchiveEntry.new1();
        try {
            boolean directory = item.source() == null;
            ArchiveEntry.setPathnameUtf8(header, item.path());
            ArchiveEntry.setFiletype(header, directory ? ArchiveEntry.AE_IFDIR : ArchiveEntry.AE_IFREG);
            ArchiveEntry.setPerm(header, directory ? 0755 : 0644);
            ArchiveEntry.setSize(header, directory ? 0 : item.size());
            if (item.modified() > 0) ArchiveEntry.setMtime(header, item.modified() / 1000, 0);
            Archive.writeHeader(archive, header);
            if (!directory) {
                try (InputStream input = item.source().open()) {
                    if (input == null) throw new IOException("Missing ZIP source");
                    long remaining = item.size();
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkCancelled(cancelled);
                        if (count > remaining) throw new IOException("ZIP source grew during creation");
                        ByteBuffer block = ByteBuffer.wrap(buffer, 0, count);
                        Archive.writeData(archive, block);
                        if (block.hasRemaining()) throw new IOException("Incomplete ZIP write");
                        remaining -= count;
                    }
                    if (remaining != 0) throw new IOException("ZIP source was shortened");
                }
            }
            Archive.writeFinishEntry(archive);
        } finally {
            ArchiveEntry.free(header);
        }
    }

    private static int readEntries(long archive, boolean zip, boolean probePassword, BooleanSupplier cancelled,
            StreamArchive.Visitor visitor)
            throws IOException {
        long total = 0;
        int count = 0, skipped = 0;
        while (true) {
            checkCancelled(cancelled);
            long header = Archive.readNextHeader(archive);
            if (header == 0) return skipped;
            if (++count > MAX_RECORDS) throw new IOException("RAR entry limit");
            int type = ArchiveEntry.filetype(header);
            boolean directory = type == ArchiveEntry.AE_IFDIR;
            String name = ArchiveEntry.pathnameUtf8(header);
            if (name == null) {
                byte[] bytes = ArchiveEntry.pathname(header);
                if (bytes != null) name = new String(bytes, StandardCharsets.UTF_8);
            }
            if (!zip && ArchiveEntry.isEncrypted(header)) throw new RarPasswordUnsupported();
            if (!StreamArchive.validPath(name) || (!directory && name.endsWith("/"))
                    || (type != ArchiveEntry.AE_IFREG && !directory)
                    || ArchiveEntry.hardlinkIsSet(header)) {
                skipped++;
                Archive.readDataSkip(archive);
                continue;
            }
            long size = directory ? 0 : ArchiveEntry.size(header);
            if (size < 0 || size > MAX_SIZE - total) throw new IOException("RAR output limit");
            total += size;
            if (directory && !name.endsWith("/")) name += "/";
            long seconds = ArchiveEntry.mtime(header);
            long mtime = ArchiveEntry.mtimeIsSet(header) && seconds >= 0 && seconds <= Long.MAX_VALUE / 1000
                    ? seconds * 1000 : -1;
            Member member = new Member(archive, size, cancelled);
            if (probePassword && !directory && ArchiveEntry.isEncrypted(header)) {
                member.read();
                probePassword = false;
            }
            visitor.visit(new StreamArchive.Entry(name, size, mtime, directory), member);
            if (member.started && !member.done && member.remaining == 0) member.read();
            Archive.readDataSkip(archive);
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
    }

    private static final class Member extends InputStream {
        private final long archive;
        private final BooleanSupplier cancelled;
        private final byte[] single = new byte[1];
        private long remaining;
        private boolean started, done;

        Member(long archive, long size, BooleanSupplier cancelled) {
            this.archive = archive;
            this.cancelled = cancelled;
            remaining = size;
        }

        @Override public int read() throws IOException {
            return read(single, 0, 1) == -1 ? -1 : single[0] & 255;
        }

        @Override public int read(byte[] bytes, int offset, int count) throws IOException {
            java.util.Objects.checkFromIndexSize(offset, count, bytes.length);
            if (count == 0) return 0;
            if (done) return -1;
            checkCancelled(cancelled);
            started = true;
            ByteBuffer target = ByteBuffer.wrap(bytes, offset, (int) Math.min(count, Math.max(1, remaining)));
            Archive.readData(archive, target);
            int actual = target.position() - offset;
            if (actual == 0) {
                if (remaining != 0) throw new EOFException("Truncated RAR member");
                done = true;
                return -1;
            }
            if (actual > remaining) throw new IOException("RAR member data exceeds its declared size");
            remaining -= actual;
            return actual;
        }
    }

    private NativeArchive() {}
}
