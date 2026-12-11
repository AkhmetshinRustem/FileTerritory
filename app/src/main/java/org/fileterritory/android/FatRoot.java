package org.fileterritory.android;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/** Bounded root directory traversal for FAT volumes with 512-byte sectors. */
final class FatRoot {
    record Entry(String name, boolean directory, long size, long cluster, boolean contiguous, long initialized,
            boolean readOnly) {
        Entry(String name, boolean directory, long size, long cluster, boolean contiguous, long initialized) {
            this(name, directory, size, cluster, contiguous, initialized, false);
        }
        Entry(String name, boolean directory, long size, long cluster) {
            this(name, directory, size, cluster, false, size);
        }
    }
    record Listing(String type, List<Entry> entries, boolean truncated) {}
    interface Sectors { byte[] read(long sector) throws IOException, java.security.GeneralSecurityException; }

    private static final int LIMIT = 4096;
    private static final Charset SHORT_NAME_CHARSET = Charset.forName("IBM437");
    static final int[] LONG_NAME_OFFSETS = {1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30};

    static Listing read(byte[] boot, long volumeSectors, Sectors sectors)
            throws IOException, java.security.GeneralSecurityException {
        return read(boot, volumeSectors, sectors, 0);
    }

    static Listing read(byte[] boot, long volumeSectors, Sectors sectors, long directoryCluster)
            throws IOException, java.security.GeneralSecurityException {
        Geometry volume = geometry(boot, volumeSectors);
        if (volume == null) return null;
        Directory directory = new Directory(volume.fat32());
        if (!volume.fat32() && directoryCluster == 0) {
            for (long i = 0; i < volume.rootSectors(); i++) {
                int count = (int) Math.min(16, volume.rootEntries() - 16 * i);
                if (directory.scan(sectors.read(volume.rootStart() + i), count)) break;
            }
        } else {
            long cluster = directoryCluster == 0 ? volume.rootCluster() : directoryCluster;
            HashSet<Long> visited = new HashSet<>();
            int scannedSectors = 0;
            chain: while (true) {
                long firstSector = volume.firstSector(cluster, visited);
                for (int i = 0; i < volume.perCluster(); i++) {
                    if (++scannedSectors > LIMIT) {
                        directory.truncated = true;
                        break chain;
                    }
                    if (directory.scan(sectors.read(firstSector + i), 16)) break chain;
                }
                cluster = volume.next(cluster, sectors);
                if (cluster >= reservedCluster(volume.type()) + 8) break;
            }
        }
        return new Listing(volume.type(), List.copyOf(directory.entries), directory.truncated);
    }

    static byte[] readFile(byte[] boot, long volumeSectors, Sectors sectors, Entry entry, int limit)
            throws IOException, java.security.GeneralSecurityException {
        if (entry.directory() || entry.size() < 0 || entry.size() > limit) {
            throw new IOException("Cannot preview this entry");
        }
        byte[] content = new byte[(int) entry.size()];
        if (content.length == 0) return content;
        boolean complete = false;
        try {
            RandomFile media = openRandomFile(boot, volumeSectors, entry);
            if (media.readAt(0, content, 0, content.length, sectors) != content.length) {
                throw new IOException("Incomplete file");
            }
            complete = true;
            return content;
        } finally {
            if (!complete) Arrays.fill(content, (byte) 0);
        }
    }

    static RandomFile openRandomFile(byte[] boot, long volumeSectors, Entry entry) throws IOException {
        if (entry.directory() || entry.size() < 0) throw new IOException("Invalid file");
        Geometry volume = ExFat.matches(boot) ? ExFat.geometry(boot, volumeSectors) : geometry(boot, volumeSectors);
        if (volume == null) throw new IOException("Invalid FAT geometry");
        return new RandomFile(volume, entry);
    }

    /** The index contains cluster numbers only. Decrypted file data is read on demand. */
    static final class RandomFile implements VolumeFile {
        private static final int MAX_CLUSTERS = 1_048_576;
        private final Geometry volume;
        private final Entry entry;
        private final int clusterBytes;
        private final int needed;
        private final ClusterSet visited = new ClusterSet();
        private int[] clusters = new int[32];
        private int indexed;

        private RandomFile(Geometry volume, Entry entry) throws IOException {
            this.volume = volume;
            this.entry = entry;
            clusterBytes = volume.perCluster() * 512;
            long count = entry.size() == 0 ? 0 : (entry.size() - 1) / clusterBytes + 1;
            if ((!entry.contiguous() && count > MAX_CLUSTERS) || count > volume.clusters()
                    || entry.initialized() < 0 || entry.initialized() > entry.size()) {
                throw new IOException("Media needs too many clusters");
            }
            needed = (int) count;
        }

        @Override public long size() { return entry.size(); }

        long sectorAt(long fileOffset, Sectors sectors) throws IOException, java.security.GeneralSecurityException {
            if (fileOffset < 0 || fileOffset >= entry.initialized()) throw new IOException("Offset outside initialized data");
            long index = fileOffset / clusterBytes;
            long cluster = entry.contiguous() ? entry.cluster() + index
                    : Integer.toUnsignedLong(clusterAt((int) index, sectors));
            if (cluster < 2 || cluster > volume.clusters() + 1 || cluster >= reservedCluster(volume.type())) {
                throw new IOException("Invalid media cluster");
            }
            return volume.dataStart() + (cluster - 2) * volume.perCluster() + fileOffset % clusterBytes / 512;
        }

        void validateChainEnd(Sectors sectors) throws IOException, java.security.GeneralSecurityException {
            if (!entry.contiguous() && needed > 0
                    && volume.next(Integer.toUnsignedLong(clusterAt(needed - 1, sectors)), sectors)
                    < reservedCluster(volume.type()) + 8) throw new IOException("FAT chain does not match file size");
        }

        @Override public int readAt(long position, byte[] destination, int offset, int count, Sectors sectors)
                throws IOException, java.security.GeneralSecurityException {
            if (position < 0 || offset < 0 || count < 0 || offset > destination.length - count) {
                throw new IOException("Invalid media range");
            }
            if (count == 0) return 0;
            if (position >= entry.size()) return -1;
            int limit = (int) Math.min(count, entry.size() - position);
            int written = 0;
            while (written < limit) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                long fileOffset = position + written;
                if (fileOffset >= entry.initialized()) {
                    Arrays.fill(destination, offset + written, offset + limit, (byte) 0);
                    return limit;
                }
                long sector = sectorAt(fileOffset, sectors);
                int withinSector = (int) (fileOffset % 512);
                byte[] page = sectors.read(sector);
                try {
                    int copied = (int) Math.min(Math.min(limit - written, 512 - withinSector),
                            entry.initialized() - fileOffset);
                    System.arraycopy(page, withinSector, destination, offset + written, copied);
                    written += copied;
                } finally {
                    Arrays.fill(page, (byte) 0);
                }
            }
            return written;
        }

        private int clusterAt(int index, Sectors sectors) throws IOException, java.security.GeneralSecurityException {
            while (indexed <= index) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                long candidate = indexed == 0 ? entry.cluster() : volume.next(Integer.toUnsignedLong(clusters[indexed - 1]), sectors);
                if (candidate < 2 || candidate > volume.clusters() + 1 || candidate >= reservedCluster(volume.type())
                        || !visited.add((int) candidate)) {
                    throw new IOException("Invalid media cluster chain");
                }
                if (indexed == clusters.length) clusters = Arrays.copyOf(clusters, Math.min(needed, indexed * 2));
                clusters[indexed++] = (int) candidate;

            }
            return (int) clusters[index];
        }
    }

    private static final class ClusterSet {
        private int[] keys = new int[64];
        private int used;

        boolean add(int key) {
            if (used * 2 >= keys.length) {
                int[] old = keys;
                keys = new int[old.length * 2];
                used = 0;
                for (int value : old) if (value != 0) add(value);
            }
            int hash = key * 0x9e3779b9;
            int slot = (hash ^ (hash >>> 16)) & (keys.length - 1);
            while (keys[slot] != 0) {
                if (keys[slot] == key) return false;
                slot = (slot + 1) & (keys.length - 1);
            }
            keys[slot] = key;
            used++;
            return true;
        }
    }

    record Geometry(String type, boolean fat32, int perCluster, int rootEntries,
            long rootStart, long rootSectors, long dataStart, long clusters, long fatStart,
            long fatSectors, long rootCluster) {
        long firstSector(long cluster, HashSet<Long> visited) throws IOException {
            if (cluster < 2 || cluster > clusters + 1 || cluster >= reservedCluster(type)
                    || !visited.add(cluster)) throw new IOException("Invalid FAT cluster chain");
            return dataStart + (cluster - 2) * perCluster;
        }

        long next(long cluster, Sectors sectors) throws IOException, java.security.GeneralSecurityException {
            long next = nextCluster(type, cluster, fatStart, fatSectors, sectors);
            long reserved = reservedCluster(type);
            if (next >= reserved && next < reserved + 8) throw new IOException("Reserved FAT cluster");
            return next;
        }
    }

    static Geometry geometry(byte[] boot, long volumeSectors) throws IOException {
        ByteBuffer bpb = littleEndian(boot);
        if (bpb.getShort(510) != (short) 0xaa55 || u16(bpb, 11) != 512
                || (boot[0] != (byte) 0xeb && boot[0] != (byte) 0xe9)) return null;
        int perCluster = Byte.toUnsignedInt(boot[13]);
        int reserved = u16(bpb, 14);
        int copies = Byte.toUnsignedInt(boot[16]);
        int rootEntries = u16(bpb, 17);
        long total = u16(bpb, 19);
        if (total == 0) total = u32(bpb, 32);
        long fatSectors = u16(bpb, 22);
        boolean extended = fatSectors == 0;
        if (extended) fatSectors = u32(bpb, 36);
        long rootStart = reserved + copies * fatSectors;
        long rootSectors = (rootEntries + 15) / 16;
        long dataStart = rootStart + rootSectors;
        if (perCluster == 0 || perCluster > 128 || Integer.bitCount(perCluster) != 1
                || reserved == 0 || copies == 0 || fatSectors == 0 || total > volumeSectors
                || total <= dataStart) return null;

        long clusters = (total - dataStart) / perCluster;
        String type = clusters < 4085 ? "FAT12" : clusters < 65525 ? "FAT16" : "FAT32";
        boolean fat32 = type.equals("FAT32");
        if (fat32 != extended || fat32 != (rootEntries == 0)) return null;


        int flags = fat32 ? u16(bpb, 40) : 0;
        int activeFat = (flags & 128) == 0 ? 0 : flags & 15;
        if (activeFat >= copies || clusters >= 0x0ffffff5L) throw new IOException("Invalid FAT geometry");
        return new Geometry(type, fat32, perCluster, rootEntries, rootStart, rootSectors, dataStart,
                clusters, reserved + activeFat * fatSectors, fatSectors, fat32 ? u32(bpb, 44) : 0);
    }

    private static long reservedCluster(String type) {
        return switch (type) {
            case "FAT12" -> 0xff0;
            case "FAT16" -> 0xfff0;
            case "exFAT" -> 0xfffffff0L;
            default -> 0x0ffffff0;
        };
    }

    private static long nextCluster(String type, long cluster, long start, long count, Sectors sectors)
            throws IOException, java.security.GeneralSecurityException {
        long offset = switch (type) {
            case "FAT12" -> cluster + cluster / 2;
            case "FAT16" -> cluster * 2;
            default -> cluster * 4;
        };
        int width = type.equals("FAT32") || type.equals("exFAT") ? 4 : 2;
        if (offset + width > count * 512) throw new IOException("FAT entry outside table");
        int index = (int) (offset % 512);
        byte[] page = sectors.read(start + offset / 512);
        try {
            if (width == 4) {
                long value = u32(littleEndian(page), index);
                return type.equals("exFAT") ? value : value & 0x0fffffffL;
            }
            int value;
            if (index == 511) {
                byte[] next = sectors.read(start + offset / 512 + 1);
                try {
                    value = Byte.toUnsignedInt(page[511]) | (Byte.toUnsignedInt(next[0]) << 8);
                } finally {
                    Arrays.fill(next, (byte) 0);
                }
            } else {
                value = u16(littleEndian(page), index);
            }
            if (!type.equals("FAT12")) return value;
            return (cluster & 1) == 0 ? value & 0xfff : value >>> 4;
        } finally {
            Arrays.fill(page, (byte) 0);
        }
    }

    static final class Directory {
        final List<Entry> entries = new ArrayList<>();
        final boolean fat32;
        Directory(boolean fat32) { this.fat32 = fat32; }

        final char[] longName = new char[260];
        int next = -1;
        int checksum;
        boolean truncated;

        boolean scan(byte[] page, int count) throws IOException {
            try {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                ByteBuffer bytes = littleEndian(page);
                for (int offset = 0; offset < count * 32; offset += 32) {
                    int first = Byte.toUnsignedInt(page[offset]);
                    if (first == 0) return true;
                    if (first == 0xe5) {
                        next = -1;
                        continue;
                    }
                    int attr = Byte.toUnsignedInt(page[offset + 11]);
                    if (attr == 15) {
                        readLongName(bytes, offset, first);
                        continue;
                    }
                    String name = getName(page, offset);
                    next = -1;
                    if ((attr & 8) != 0 || name.isEmpty() || name.equals(".") || name.equals("..")) continue;
                    if (entries.size() == LIMIT) {
                        truncated = true;
                        return true;
                    }
                    long cluster = u16(bytes, offset + 26);
                    if (fat32) cluster |= (long) (u16(bytes, offset + 20) & 0xfff) << 16;
                    long size = u32(bytes, offset + 28);
                    entries.add(new Entry(name, (attr & 16) != 0, size, cluster, false, size, (attr & 1) != 0));
                }
                return false;
            } finally {
                Arrays.fill(page, (byte) 0);
            }
        }

        private void readLongName(ByteBuffer bytes, int offset, int sequence) {
            int ordinal = sequence & 31;
            if ((sequence & 64) != 0) {
                next = ordinal;
                checksum = Byte.toUnsignedInt(bytes.get(offset + 13));
                Arrays.fill(longName, (char) 0);
            }
            if (ordinal < 1 || ordinal > 20 || next != ordinal
                    || checksum != Byte.toUnsignedInt(bytes.get(offset + 13))) {
                next = -1;
                return;
            }
            for (int i = 0; i < LONG_NAME_OFFSETS.length; i++) {
                longName[(ordinal - 1) * 13 + i] = bytes.getChar(offset + LONG_NAME_OFFSETS[i]);
            }
            next--;
        }

        private String getName(byte[] page, int offset) {
            int sum = 0;
            for (int i = 0; i < 11; i++) {
                sum = (((sum & 1) << 7) + (sum >>> 1) + Byte.toUnsignedInt(page[offset + i])) & 255;
            }
            if (next == 0 && sum == checksum) {
                int length = 0;
                while (length < 255 && longName[length] != 0 && longName[length] != 0xffff) length++;
                if (length > 0) return new String(longName, 0, length);
            }
            if (page[offset] == 5) page[offset] = (byte) 0xe5;
            String base = new String(page, offset, 8, SHORT_NAME_CHARSET).stripTrailing();
            String extension = new String(page, offset + 8, 3, SHORT_NAME_CHARSET).stripTrailing();
            return extension.isEmpty() ? base : base + "." + extension;
        }
    }

    private static ByteBuffer littleEndian(byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int u16(ByteBuffer data, int offset) {
        return Short.toUnsignedInt(data.getShort(offset));
    }

    private static long u32(ByteBuffer data, int offset) {
        return Integer.toUnsignedLong(data.getInt(offset));
    }

    private FatRoot() {}
}






