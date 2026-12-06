package org.fileterritory.android;

import java.io.IOException;
import java.io.EOFException;
import java.io.InputStream;
import java.nio.channels.SeekableByteChannel;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import org.apache.commons.compress.PasswordRequiredException;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.sevenz.SevenZMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.tukaani.xz.LZMA2Options;

final class SevenZArchive {
    private static final int ENTRY_LIMIT = 20_000;
    private static final int MEMORY_KIB = 96 * 1024;
    private static final long SIZE_LIMIT = 16L << 30;
    private static final int UNIX_EXTENSION = 0x8000;
    record Item(String path, long modified, ZipWriter.Source source) {}

    static int scan(SeekableByteChannel channel, BooleanSupplier cancelled, StreamArchive.Visitor visitor)
            throws IOException {
        return scan(channel, null, false, cancelled, visitor);
    }

    static int scan(SeekableByteChannel channel, char[] password, boolean probePassword,
            BooleanSupplier cancelled, StreamArchive.Visitor visitor) throws IOException {
        checkCancelled(cancelled);
        try (SevenZFile archive = SevenZFile.builder().setSeekableByteChannel(channel)
                .setPassword(password).setMaxMemoryLimitKiB(MEMORY_KIB).get()) {
            int count = 0, skipped = 0;
            long total = 0;
            boolean checked = false;
            for (SevenZArchiveEntry entry : archive.getEntries()) {
                checkCancelled(cancelled);
                if (++count > ENTRY_LIMIT) throw new IOException("7z entry limit");
                boolean directory = entry.isDirectory();
                String name = entry.getName();
                if (entry.isAntiItem() || specialFile(entry) || !StreamArchive.validPath(name)
                        || (!directory && name.endsWith("/"))) {
                    skipped++;
                    continue;
                }
                long size = directory ? 0 : entry.getSize();
                if (size < 0 || size > SIZE_LIMIT - total || size > 0 && !entry.hasStream())
                    throw new IOException("Invalid 7z member size");
                if (probePassword && password == null && !checked && !directory && size > 0) {
                    checked = true;
                    try (InputStream input = archive.getInputStream(entry)) {
                        input.read();
                    } catch (PasswordRequiredException required) {
                        throw required;
                    } catch (IOException unreadable) {
                        // A listing can still be shown when a member cannot be decoded.
                    }
                }
                total += size;
                if (directory && !name.endsWith("/")) name += "/";
                long modified = entry.getHasLastModifiedDate() ? entry.getLastModifiedDate().getTime() : -1;
                InputStream data = directory || !entry.hasStream()
                        ? InputStream.nullInputStream() : new Member(archive, entry, cancelled);
                visitor.visit(new StreamArchive.Entry(name, size, modified, directory), data);
            }
            return skipped;
        }
    }

    private static boolean specialFile(SevenZArchiveEntry entry) {
        if (!entry.getHasWindowsAttributes()) return false;
        int attributes = entry.getWindowsAttributes();
        if ((attributes & UNIX_EXTENSION) == 0) return false;
        int unixType = (attributes >>> 16) & 0170000;
        return unixType != 0 && unixType != 0040000 && unixType != 0100000;
    }

    static void write(SeekableByteChannel channel, List<Item> items, BooleanSupplier cancelled) throws IOException {
        if (items.size() > ENTRY_LIMIT) throw new IOException("7z entry limit");
        var seen = new HashSet<String>();
        for (Item item : items) {
            checkCancelled(cancelled);
            boolean directory = item.source() == null;
            String path = item.path();
            if (!StreamArchive.validPath(path) || directory != path.endsWith("/"))
                throw new IOException("Unsafe 7z member");
            String key = directory ? path.substring(0, path.length() - 1) : path;
            if (!seen.add(key.toLowerCase(Locale.ROOT))) throw new IOException("Duplicate 7z member");
        }
        checkCancelled(cancelled);
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        try (var archive = new SevenZOutputFile(channel)) {
            archive.setContentMethods(List.of(new SevenZMethodConfiguration(SevenZMethod.LZMA2, new LZMA2Options(3))));
            for (Item item : items) {
                checkCancelled(cancelled);
                boolean directory = item.source() == null;
                SevenZArchiveEntry entry = new SevenZArchiveEntry();
                entry.setName(directory ? item.path().substring(0, item.path().length() - 1) : item.path());
                entry.setDirectory(directory);
                if (item.modified() > 0) entry.setLastModifiedDate(new Date(item.modified()));
                archive.putArchiveEntry(entry);
                if (!directory) {
                    try (InputStream input = item.source().open()) {
                        if (input == null) throw new IOException("Missing 7z source");
                        int count;
                        while ((count = input.read(buffer)) >= 0) {
                            checkCancelled(cancelled);
                            if (count > SIZE_LIMIT - total) throw new IOException("7z output limit");
                            total += count;
                            archive.write(buffer, 0, count);
                        }
                    }
                }
                archive.closeArchiveEntry();
            }
            checkCancelled(cancelled);
            archive.finish();
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
    }

    // Defer opening the decoder until the visitor requests contents. Listing only reads metadata.
    private static final class Member extends InputStream {
        private final SevenZFile archive;
        private final SevenZArchiveEntry entry;
        private final BooleanSupplier cancelled;
        private final byte[] single = new byte[1];
        private InputStream data;
        private CRC32 checksum;
        private long remaining;

        Member(SevenZFile archive, SevenZArchiveEntry entry, BooleanSupplier cancelled) {
            this.archive = archive;
            this.entry = entry;
            this.cancelled = cancelled;
            remaining = entry.getSize();
        }

        @Override public int read() throws IOException {
            return read(single, 0, 1) < 0 ? -1 : single[0] & 255;
        }

        @Override public int read(byte[] bytes, int offset, int count) throws IOException {
            Objects.checkFromIndexSize(offset, count, bytes.length);
            if (count == 0) return 0;
            if (remaining == 0) return -1;
            checkCancelled(cancelled);
            if (data == null) {
                data = archive.getInputStream(entry);
                if (entry.getHasCrc()) checksum = new CRC32();
            }
            int read = data.read(bytes, offset, (int) Math.min(count, remaining));
            if (read < 0) throw new EOFException("Truncated 7z member");
            remaining -= read;
            if (checksum != null) {
                checksum.update(bytes, offset, read);
                if (remaining == 0 && checksum.getValue() != entry.getCrcValue())
                    throw new IOException("7z member checksum mismatch");
            }
            return read;
        }
    }

    private SevenZArchive() {}
}
