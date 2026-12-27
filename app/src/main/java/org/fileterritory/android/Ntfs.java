package org.fileterritory.android;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;

/** Read-only NTFS 3.x metadata and unnamed data streams. */
final class Ntfs {
    private static final long REF_MASK = 0x0000ffffffffffffL;
    private static final int MAX_INDEX_BLOCKS = 2048;
    private static final int MAX_ENTRIES = 16384;
    private static final int DATA = 0x80, INDEX_ROOT = 0x90, INDEX_ALLOCATION = 0xa0, REPARSE = 0xc0;
    private static final int FILE = 0x454c4946, INDX = 0x58444e49;

    private record Run(long start, long bytes, long disk) {}

    static boolean matches(byte[] boot) {
        return boot[510] == 0x55 && boot[511] == (byte) 0xaa
                && new String(boot, 3, 8, StandardCharsets.US_ASCII).equals("NTFS    ");
    }

    static Ntfs open(byte[] boot, long limitSectors, FatRoot.Sectors sectors)
            throws IOException, GeneralSecurityException {
        ByteBuffer fields = little(boot);
        int perCluster = Byte.toUnsignedInt(boot[13]);
        long totalSectors = fields.getLong(40);
        if (u16(fields, 11) != 512 || perCluster == 0 || Integer.bitCount(perCluster) != 1
                || totalSectors <= 0 || totalSectors > limitSectors || totalSectors > Long.MAX_VALUE / 512) {
            throw new IOException("Unsupported NTFS boot sector");
        }
        int clusterBytes = 512 * perCluster;
        int recordBytes = structureSize(boot[64], clusterBytes);
        long volumeBytes = totalSectors * 512;
        long firstMft = fields.getLong(48);
        if (firstMft < 1 || firstMft > (volumeBytes - recordBytes) / clusterBytes) {
            throw new IOException("Invalid MFT location");
        }
        Ntfs geometry = new Ntfs(clusterBytes, recordBytes, volumeBytes);
        byte[] record = new byte[recordBytes];
        try {
            physical(sectors, firstMft * clusterBytes, record, 0, record.length);
            fixup(record, FILE);
            Record view = new Record(record, 0, false);
            geometry.mft = geometry.stream(view.attribute(DATA, ""), false);
            return geometry;
        } finally {
            Arrays.fill(record, (byte) 0);
        }
    }

    private final int clusterBytes, recordBytes;
    private final long volumeBytes;
    private Stream mft;

    private Ntfs(int clusterBytes, int recordBytes, long volumeBytes) {
        this.clusterBytes = clusterBytes;
        this.recordBytes = recordBytes;
        this.volumeBytes = volumeBytes;
    }

    FatRoot.Listing list(FatRoot.Entry folder, FatRoot.Sectors sectors)
            throws IOException, GeneralSecurityException {
        long reference = folder == null ? 5 : folder.cluster();
        try (Record record = readRecord(reference, sectors)) {
            if (!record.directory() || record.attribute(REPARSE, "") != null) throw new IOException("Invalid directory");
            ByteBuffer root = resident(record.attribute(INDEX_ROOT, "$I30"));
            if (root.capacity() < 32 || root.getInt(0) != 0x30) throw new IOException("Unsupported index root");
            int blockSize = root.getInt(8);
            if (blockSize < 512 || blockSize > 65536 || Integer.bitCount(blockSize) != 1) {
                throw new IOException("Unsupported index block size");
            }
            LinkedHashMap<String, FatRoot.Entry> entries = new LinkedHashMap<>();
            ArrayList<Long> blocks = new ArrayList<>();
            boolean limited = !readIndex(root, 16, entries, blocks);
            if (!limited && !blocks.isEmpty()) {
                try (Stream index = stream(record.attribute(INDEX_ALLOCATION, "$I30"), false)) {
                    HashSet<Long> visited = new HashSet<>();
                    byte[] page = new byte[blockSize];
                    int stride = clusterBytes <= blockSize ? clusterBytes : 512;
                    try {
                        for (int i = 0; i < blocks.size(); i++) {
                            long vcn = blocks.get(i);
                            if (i >= MAX_INDEX_BLOCKS) { limited = true; break; }
                            if (vcn < 0 || index.size() < blockSize || vcn > (index.size() - blockSize) / stride || !visited.add(vcn)) {
                                throw new IOException("Invalid NTFS index chain");
                            }
                            long position = vcn * stride;
                            if (position % blockSize != 0 || index.readAt(position, page, 0, page.length, sectors) != page.length) {
                                throw new IOException("Incomplete NTFS index block");
                            }
                            fixup(page, INDX);
                            ByteBuffer block = little(page);
                            if (block.getLong(16) != vcn) throw new IOException("Incorrect NTFS index block");
                            if (!readIndex(block, 24, entries, blocks)) { limited = true; break; }
                        }
                    } finally {
                        Arrays.fill(page, (byte) 0);
                    }
                }
            }
            return new FatRoot.Listing("NTFS", List.copyOf(entries.values()), limited);
        }
    }

    VolumeFile openFile(FatRoot.Entry file, FatRoot.Sectors sectors)
            throws IOException, GeneralSecurityException {
        try (Record record = readRecord(file.cluster(), sectors)) {
            if (record.directory() || record.attribute(REPARSE, "") != null) throw new IOException("Unsupported NTFS entry");
            return stream(record.attribute(DATA, ""), true);
        }
    }

    private Record readRecord(long reference, FatRoot.Sectors sectors) throws IOException, GeneralSecurityException {
        long number = reference & REF_MASK;
        if (number > Long.MAX_VALUE / recordBytes) throw new IOException("Invalid MFT reference");
        byte[] bytes = new byte[recordBytes];
        boolean complete = false;
        try {
            if (mft.readAt(number * recordBytes, bytes, 0, bytes.length, sectors) != bytes.length) {
                throw new IOException("Incomplete MFT record");
            }
            fixup(bytes, FILE);
            Record record = new Record(bytes, (int) (reference >>> 48), true);
            complete = true;
            return record;
        } finally {
            if (!complete) Arrays.fill(bytes, (byte) 0);
        }
    }

    private static boolean readIndex(ByteBuffer block, int header,
            LinkedHashMap<String, FatRoot.Entry> entries, ArrayList<Long> blocks) throws IOException {
        if (header > block.capacity() - 16) throw new IOException("Invalid index header");
        int first = block.getInt(header), used = block.getInt(header + 4);
        if (first < 16 || first > used || used > block.capacity() - header) throw new IOException("Invalid index bounds");
        int end = header + used;
        for (int offset = header + first; offset <= end - 16;) {
            int length = u16(block, offset + 8);
            int key = u16(block, offset + 10);
            int flags = u16(block, offset + 12);
            boolean child = (flags & 1) != 0;
            boolean last = (flags & 2) != 0;
            int data = length - 16 - (child ? 8 : 0);
            if (length < 16 || (length & 7) != 0 || length > end - offset || key > data) {
                throw new IOException("Invalid index entry");
            }
            if (child) {
                if (blocks.size() >= MAX_INDEX_BLOCKS) return false;
                blocks.add(block.getLong(offset + length - 8));
            }
            if (last) return true;
            if (key < 66) throw new IOException("Missing NTFS file name");
            int nameOffset = offset + 16;
            int chars = Byte.toUnsignedInt(block.get(nameOffset + 64));
            int namespace = Byte.toUnsignedInt(block.get(nameOffset + 65));
            if (chars == 0 || 66 + 2 * chars > key) throw new IOException("Invalid NTFS file name");
            long reference = block.getLong(offset);
            long size = block.getLong(nameOffset + 48);
            int attributes = block.getInt(nameOffset + 56);
            if (namespace != 2 && (reference & REF_MASK) >= 16 && size >= 0) {
                String name = utf16(block, nameOffset + 66, chars);
                if (!name.equals(".") && !name.equals("..") && name.indexOf('/') < 0 && name.indexOf('\0') < 0) {
                    if (entries.size() >= MAX_ENTRIES) return false;
                    entries.putIfAbsent(name, new FatRoot.Entry(name,
                            (attributes & 0x10000010) != 0, size, reference));
                }
            }
            offset += length;
        }
        throw new IOException("Missing index terminator");
    }

    private Stream stream(ByteBuffer attr, boolean sparseAllowed) throws IOException {
        if (attr == null) throw new IOException("Missing NTFS stream");
        if ((u16(attr, 12) & 0x40ff) != 0) throw new IOException("Compressed or encrypted NTFS stream");
        if (attr.get(8) == 0) {
            if (!sparseAllowed) throw new IOException("Expected nonresident NTFS stream");
            ByteBuffer data = resident(attr);
            byte[] bytes = new byte[data.remaining()];
            data.get(bytes);
            return new Stream(bytes.length, bytes.length, List.of(), bytes);
        }
        if (attr.capacity() < 64 || attr.getLong(16) != 0 || u16(attr, 34) != 0) {
            throw new IOException("Unsupported NTFS extent");
        }
        long size = attr.getLong(48), initialized = attr.getLong(56);
        if (size < 0 || initialized < 0 || initialized > size) throw new IOException("Invalid NTFS stream size");
        int offset = u16(attr, 32);
        long start = 0, lcn = 0;
        ArrayList<Run> runs = new ArrayList<>();
        if (offset < 64) throw new IOException("Invalid run list");
        for (; offset < attr.capacity();) {
            int marker = Byte.toUnsignedInt(attr.get(offset++));
            if (marker == 0) {
                if (start < initialized) throw new IOException("Incomplete NTFS run list");
                return new Stream(size, initialized, runs, null);
            }
            int lengthBytes = marker & 15, offsetBytes = marker >>> 4;
            if (lengthBytes < 1 || lengthBytes > 8 || offsetBytes > 8 || offset + lengthBytes + offsetBytes > attr.capacity()) {
                throw new IOException("Invalid NTFS run");
            }
            long clusters = number(attr, offset, lengthBytes, false);
            offset += lengthBytes;
            if (clusters <= 0 || clusters > (Long.MAX_VALUE - start) / clusterBytes) throw new IOException("Invalid run size");
            long length = clusters * clusterBytes, disk = -1;
            if (offsetBytes != 0) {
                long delta = number(attr, offset, offsetBytes, true);
                try { lcn = Math.addExact(lcn, delta); }
                catch (ArithmeticException overflow) { throw new IOException("Invalid run offset"); }
                if (lcn < 0 || length > volumeBytes || lcn > (volumeBytes - length) / clusterBytes) {
                    throw new IOException("Run outside NTFS volume");
                }
                disk = lcn * clusterBytes;
            } else if (!sparseAllowed) throw new IOException("Sparse NTFS metadata");
            runs.add(new Run(start, length, disk));
            start += length;
            offset += offsetBytes;
        }
        throw new IOException("Missing run terminator");
    }

    private static final class Stream implements VolumeFile {
        private final long size, initialized;
        private final List<Run> runs;
        private final byte[] resident;

        Stream(long size, long initialized, List<Run> runs, byte[] resident) {
            this.size = size;
            this.initialized = initialized;
            this.runs = runs;
            this.resident = resident;
        }

        @Override public long size() { return size; }

        @Override public synchronized int readAt(long position, byte[] output, int offset, int count, FatRoot.Sectors sectors)
                throws IOException, GeneralSecurityException {
            if (position < 0 || offset < 0 || count < 0 || offset > output.length - count) throw new IOException("Invalid range");
            if (count == 0) return 0;
            if (position >= size) return -1;
            int length = (int) Math.min(count, size - position);
            if (resident != null) {
                System.arraycopy(resident, (int) position, output, offset, length);
                return length;
            }
            int written = 0;
            while (written < length) {
                long current = position + written;
                if (current >= initialized) {
                    Arrays.fill(output, offset + written, offset + length, (byte) 0);
                    break;
                }
                Run run = findRun(current);
                long delta = current - run.start();
                int chunk = (int) Math.min(Math.min(length - written, initialized - current), run.bytes() - delta);
                if (run.disk() < 0) Arrays.fill(output, offset + written, offset + written + chunk, (byte) 0);
                else physical(sectors, run.disk() + delta, output, offset + written, chunk);
                written += chunk;
            }
            return length;
        }

        private Run findRun(long position) throws IOException {
            int start = 0, end = runs.size();
            while (start < end) {
                int middle = (start + end) >>> 1;
                Run run = runs.get(middle);
                if (position < run.start()) end = middle;
                else if (position - run.start() >= run.bytes()) start = middle + 1;
                else return run;
            }
            throw new IOException("Missing NTFS data run");
        }

        @Override public synchronized void close() {
            if (resident != null) Arrays.fill(resident, (byte) 0);
        }
    }

    private static final class Record implements AutoCloseable {
        private final byte[] bytes;
        private final ByteBuffer fields;
        private final int first, end;

        Record(byte[] bytes, int sequence, boolean used) throws IOException {
            this.bytes = bytes;
            fields = little(bytes);
            first = u16(fields, 20);
            end = fields.getInt(24);
            if (first < 42 || first > end - 4 || end > bytes.length
                    || (sequence != 0 && sequence != u16(fields, 16))
                    || (used && ((u16(fields, 22) & 1) == 0 || fields.getLong(32) != 0))) {
                throw new IOException("Invalid or stale NTFS record");
            }
        }

        boolean directory() { return (u16(fields, 22) & 2) != 0; }

        ByteBuffer attribute(int type, String name) throws IOException {
            for (int at = first; at <= end - 4;) {
                int found = fields.getInt(at);
                if (found == -1) return null;
                if (at > end - 16) throw new IOException("Invalid NTFS attribute header");
                int length = fields.getInt(at + 4);
                if (length < 24 || length > end - at) throw new IOException("Invalid NTFS attribute size");
                int chars = Byte.toUnsignedInt(fields.get(at + 9));
                int offset = u16(fields, at + 10);
                if (chars != 0 && (offset < 16 || offset + chars * 2 > length)) throw new IOException("Invalid attribute name");
                if (found == type && (chars == 0 ? name.isEmpty() : name.equals(utf16(fields, at + offset, chars)))) {
                    return fields.slice(at, length).order(ByteOrder.LITTLE_ENDIAN);
                }
                at += length;
            }
            return null;
        }

        @Override public void close() { Arrays.fill(bytes, (byte) 0); }
    }

    private static ByteBuffer resident(ByteBuffer attr) throws IOException {
        if (attr == null || attr.capacity() < 24 || attr.get(8) != 0) throw new IOException("Missing resident attribute");
        int length = attr.getInt(16), offset = u16(attr, 20);
        if (offset < 24 || length < 0 || length > attr.capacity() - offset) throw new IOException("Invalid resident attribute");
        return attr.slice(offset, length).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int structureSize(byte size, int clusterBytes) throws IOException {
        long bytes = size < 0 && size >= -16 ? 1L << -size : size > 0 ? (long) size * clusterBytes : 0;
        if (bytes < 512 || bytes > 65536 || Long.bitCount(bytes) != 1) throw new IOException("Invalid NTFS record size");
        return (int) bytes;
    }

    private static void fixup(byte[] record, int signature) throws IOException {
        ByteBuffer data = little(record);
        int sequence = u16(data, 4), words = u16(data, 6);
        if (data.getInt(0) != signature || sequence < 8 || words != record.length / 512 + 1
                || sequence + words * 2 > 510) throw new IOException("Invalid NTFS update sequence");
        short tag = data.getShort(sequence);
        for (int i = 1; i < words; i++) {
            int end = i * 512 - 2;
            if (data.getShort(end) != tag) throw new IOException("Mismatched NTFS update sequence");
            data.putShort(end, data.getShort(sequence + i * 2));
        }
    }

    private static void physical(FatRoot.Sectors sectors, long position, byte[] output, int offset, int count)
            throws IOException, GeneralSecurityException {
        while (count > 0) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
            int within = (int) (position % 512);
            byte[] page = sectors.read(position / 512);
            try {
                int amount = Math.min(count, 512 - within);
                System.arraycopy(page, within, output, offset, amount);
                position += amount;
                offset += amount;
                count -= amount;
            } finally {
                Arrays.fill(page, (byte) 0);
            }
        }
    }

    private static long number(ByteBuffer bytes, int offset, int count, boolean signed) {
        long value = 0;
        for (int i = count - 1; i >= 0; i--) value = (value << 8) | Byte.toUnsignedInt(bytes.get(offset + i));
        if (signed && count < 8 && bytes.get(offset + count - 1) < 0) value |= -1L << (count * 8);
        return value;
    }

    private static ByteBuffer little(byte[] data) { return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN); }
    private static int u16(ByteBuffer data, int offset) { return Short.toUnsignedInt(data.getShort(offset)); }

    private static String utf16(ByteBuffer source, int offset, int chars) {
        char[] name = new char[chars];
        for (int i = 0; i < chars; i++) name[i] = source.getChar(offset + i * 2);
        return new String(name);
    }
}


