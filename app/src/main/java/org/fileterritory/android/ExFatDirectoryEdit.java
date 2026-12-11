package org.fileterritory.android;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Edits a single-FAT exFAT volume using the allocation bitmap and volume uppercase table. */
final class ExFatDirectoryEdit implements AutoCloseable {
    private static final long END = 0xffffffffL;
    private static final int DIRECTORY_LIMIT = 4096;
    private static final long ALLOCATION_SCAN_LIMIT = 16L * 1024 * 1024;
    private final FatRoot.Geometry geometry;
    private final FatRoot.Sectors source;
    private final Map<Long, byte[]> changes = new LinkedHashMap<>();
    private final HashSet<Long> systemClusters = new HashSet<>();
    private final int clusterBytes;
    private final long backupBoot;
    private final char[] uppercase = new char[65536];
    private List<Long> bitmap;

    private record Slot(long sector, int offset) {}
    private record Member(FatRoot.Entry entry, int start, byte[] set) {}
    private record Directory(List<Slot> slots, byte[] types, List<Member> members, List<Long> clusters) {}
    private record Allocation(List<Long> clusters, boolean contiguous) {}
    record EditResult(FatRoot.Entry entry, FatRoot.Entry folder) {}

    ExFatDirectoryEdit(byte[] boot, FatRoot.Geometry geometry, FatRoot.Sectors source)
            throws IOException, GeneralSecurityException {
        this.geometry = geometry;
        this.source = source;
        clusterBytes = geometry.perCluster() * 512;
        backupBoot = 12L << (boot[108] - 9);
        readSystemEntries();
    }

    Map<Long, byte[]> changes() { return changes; }

    String duplicateName(FatRoot.Entry folder, String original) throws IOException, GeneralSecurityException {
        var members = readDirectory(folder).members();
        return DuplicateNames.choose(original, false, 255,
                name -> members.stream().anyMatch(member -> equalNames(name, member.entry().name())));
    }

    EditResult apply(FatRoot.Entry folder, FatRoot.Entry ancestor, boolean ancestorKnown,
            FatRoot.Entry entry, String name, boolean directory, byte[] content)
            throws IOException, GeneralSecurityException {
        if (name != null) validateName(name);
        Directory parent = readDirectory(folder);
        for (long cluster : parent.clusters()) verifyAllocated(cluster);
        Member existing = null;
        for (Member member : parent.members()) {
            if (member.entry().equals(entry)) existing = member;
            else if (name != null && equalNames(name, member.entry().name())) throw new IOException("Entry already exists");
        }
        if (entry != null && (existing == null || entry.readOnly())) throw new IOException("Entry changed or is read-only");

        if (entry != null && name == null) {
            if (entry.directory() && !readDirectory(entry).members().isEmpty()) throw new IOException("Directory is not empty");
            retire(parent, existing);
            release(entry, parent);
            return new EditResult(null, folder);
        }

        long length = entry == null ? 0 : entry.size();
        long initialized = entry == null ? 0 : entry.initialized();
        long first = entry == null ? 0 : entry.cluster();
        boolean contiguous = entry == null || entry.contiguous();
        if (content != null || entry == null && directory) {
            length = directory ? clusterBytes : content.length;
            initialized = length;
            int count = (int) ((length + clusterBytes - 1) / clusterBytes);
            Allocation allocation = entry == null ? allocate(count, parent, directory)
                    : resizeAllocation(entry, parent, count);
            first = count == 0 ? 0 : allocation.clusters().get(0);
            contiguous = allocation.contiguous();
            if (entry == null) writeNew(allocation, directory, content);
            else writeData(allocation, false, content);
        }

        byte[] set = entrySet(existing, name, directory, length, initialized, first, contiguous, content != null);
        int start = findSlots(parent, existing, set.length / 32);
        while (start < 0 && (folder == null || ancestorKnown)) {
            folder = extendDirectory(parent, folder, ancestor);
            parent = readDirectory(folder);
            start = findSlots(parent, existing, set.length / 32);
        }
        if (start < 0) throw new IOException("No exFAT directory slots available");
        if (existing != null) retire(parent, existing);
        writeEntrySet(parent, start, set);
        int next = start + set.length / 32;
        if (next < parent.slots().size() && parent.types()[next] == 0) {
            Slot slot = parent.slots().get(next);
            page(slot.sector())[slot.offset()] = 0;
        }
        var updated = new FatRoot.Entry(name, directory, length, first, contiguous && length != 0, initialized, false);
        return new EditResult(updated, folder);
    }

    private void readSystemEntries() throws IOException, GeneralSecurityException {
        List<Long> root = chain(geometry.rootCluster(), 0, false, DIRECTORY_LIMIT);
        checkDirectorySize(root.size());
        systemClusters.addAll(root);
        long bitmapCluster = 0, bitmapLength = 0, tableCluster = 0, tableLength = 0;
        int tableChecksum = 0;
        rootScan:
        for (long cluster : root) {
            long first = firstSector(cluster);
            for (int i = 0; i < geometry.perCluster(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                byte[] data = source.read(first + i);
                try {
                    ByteBuffer fields = fields(data);
                    for (int offset = 0; offset < 512; offset += 32) {
                        switch (Byte.toUnsignedInt(data[offset])) {
                            case 0 -> { break rootScan; }
                            case 0x81 -> {
                                if (bitmapCluster != 0 || data[offset + 1] != 0) throw new IOException("Unexpected allocation bitmap");
                                bitmapCluster = unsignedInt(fields, offset + 20);
                                bitmapLength = fields.getLong(offset + 24);
                            }
                            case 0x82 -> {
                                if (tableCluster != 0) throw new IOException("Duplicate exFAT uppercase table");
                                tableChecksum = fields.getInt(offset + 4);
                                tableCluster = unsignedInt(fields, offset + 20);
                                tableLength = fields.getLong(offset + 24);
                            }
                        }
                    }
                } finally { Arrays.fill(data, (byte) 0); }
            }
        }
        if (bitmapLength < (geometry.clusters() + 7) / 8 || tableLength < 2 || tableLength > 131072
                || (tableLength & 1) != 0) throw new IOException("Invalid exFAT system streams");
        bitmap = chain(bitmapCluster, bitmapLength, false, 1_048_576);
        List<Long> table = chain(tableCluster, tableLength, false, 256);
        protect(bitmap);
        protect(table);
        byte[] data = new byte[(int) tableLength];
        int position = 0;
        for (long cluster : table) {
            long first = firstSector(cluster);
            for (int i = 0; i < geometry.perCluster() && position < data.length; i++) {
                byte[] sector = source.read(first + i);
                int count = Math.min(512, data.length - position);
                System.arraycopy(sector, 0, data, position, count);
                Arrays.fill(sector, (byte) 0);
                position += count;
            }
        }
        int checksum = 0;
        for (byte value : data) checksum = Integer.rotateRight(checksum, 1) + Byte.toUnsignedInt(value);
        if (checksum != tableChecksum) throw new IOException("Invalid exFAT uppercase checksum");
        ByteBuffer words = fields(data);
        int index = 0;
        while (words.hasRemaining() && index < uppercase.length) {
            char value = words.getChar();
            if (value == 0xffff && index != 0xffff) {
                if (!words.hasRemaining()) throw new IOException("Incomplete exFAT uppercase table");
                int end = index + words.getChar();
                if (end <= index || end > uppercase.length) throw new IOException("Invalid exFAT uppercase run");
                while (index < end) { uppercase[index] = (char) index; index++; }
            } else uppercase[index++] = value;
        }
        if (index != uppercase.length || words.hasRemaining()) throw new IOException("Invalid exFAT uppercase table");
    }

    private void protect(List<Long> clusters) throws IOException {
        for (long cluster : clusters) {
            if (!systemClusters.add(cluster)) throw new IOException("Overlapping exFAT system streams");
        }
    }

    private List<Long> chain(long cluster, long length, boolean contiguous, int limit)
            throws IOException, GeneralSecurityException {
        long expected = length == 0 ? 0 : 1 + (length - 1) / clusterBytes;
        if (expected > limit) throw new IOException("exFAT chain exceeds edit limit");
        var visited = new HashSet<Long>();
        var result = new ArrayList<Long>();
        while (cluster != END) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
            if (result.size() == limit) throw new IOException("exFAT chain exceeds edit limit");
            geometry.firstSector(cluster, visited);
            result.add(cluster);
            if (contiguous && result.size() == expected) return result;
            cluster = contiguous ? cluster + 1 : geometry.next(cluster, this::read);
            if (expected != 0 && result.size() == expected) break;
        }
        if (result.isEmpty() || expected != 0 && (result.size() != expected || cluster != END)) {
            throw new IOException("Invalid exFAT chain length");
        }
        return result;
    }

    private Directory readDirectory(FatRoot.Entry entry) throws IOException, GeneralSecurityException {
        if (entry != null && (!entry.directory() || entry.size() % clusterBytes != 0)) {
            throw new IOException("Invalid exFAT directory layout");
        }
        var clusters = entry == null ? chain(geometry.rootCluster(), 0, false, DIRECTORY_LIMIT)
                : chain(entry.cluster(), entry.size(), entry.contiguous(), DIRECTORY_LIMIT);
        int sectors = checkDirectorySize(clusters.size());
        if (entry != null) {
            for (long cluster : clusters) {
                if (systemClusters.contains(cluster)) throw new IOException("Invalid exFAT directory cluster");
            }
        }
        var slots = new ArrayList<Slot>(sectors * 16);
        var members = new ArrayList<Member>();
        byte[] types = new byte[sectors * 16];
        byte[] set = null;
        int start = 0;
        boolean end = false;
        for (long cluster : clusters) {
            long first = firstSector(cluster);
            for (int i = 0; i < geometry.perCluster(); i++) {
                byte[] data = end ? null : read(first + i);
                try {
                    for (int offset = 0; offset < 512; offset += 32) {
                        int index = slots.size();
                        slots.add(new Slot(first + i, offset));
                        if (end) continue;
                        int type = Byte.toUnsignedInt(data[offset]);
                        types[index] = (byte) type;
                        if (type == 0 && set == null) { end = true; continue; }
                        if (type == 0x85 && set == null) {
                            int count = Byte.toUnsignedInt(data[offset + 1]) + 1;
                            if (count < 3 || count > 19) throw new IOException("Unsupported exFAT file entry set");
                            start = index;
                            set = new byte[count * 32];
                        }
                        if (set == null) {
                            if ((type & 128) != 0 && (entry != null || type != 0x81 && type != 0x82 && type != 0x83)) {
                                throw new IOException("Unsupported exFAT directory entry");
                            }
                            continue;
                        }
                        int position = (index - start) * 32;
                        System.arraycopy(data, offset, set, position, 32);
                        if (position + 32 == set.length) {
                            FatRoot.Entry parsed = ExFat.parseEntrySet(set, geometry.clusters());
                            if (parsed == null || nameHash(parsed.name()) != Short.toUnsignedInt(fields(set).getShort(36))) {
                                throw new IOException("Invalid exFAT file entry set");
                            }
                            members.add(new Member(parsed, start, set));
                            set = null;
                        }
                    }
                } finally { if (data != null) Arrays.fill(data, (byte) 0); }
            }
        }
        if (set != null) throw new IOException("Incomplete exFAT file entry set");
        return new Directory(slots, types, members, clusters);
    }

    private int findSlots(Directory folder, Member existing, int count) {
        int free = 0;
        for (int i = 0; i < folder.types().length; i++) {
            boolean original = existing != null && i >= existing.start() && i < existing.start() + existing.set().length / 32;
            free = original || (folder.types()[i] & 128) == 0 ? free + 1 : 0;
            if (free == count) return i + 1 - count;
        }
        return -1;
    }

    private int checkDirectorySize(int clusters) throws IOException {
        long sectors = (long) clusters * geometry.perCluster();
        if (sectors > DIRECTORY_LIMIT) throw new IOException("exFAT directory exceeds edit limit");
        return (int) sectors;
    }

    private FatRoot.Entry extendDirectory(Directory directory, FatRoot.Entry folder, FatRoot.Entry ancestor)
            throws IOException, GeneralSecurityException {
        checkDirectorySize(directory.clusters().size() + 1);
        Directory parent = null;
        Member member = null;
        if (folder != null) {
            parent = readDirectory(ancestor);
            member = parent.members().stream().filter(item -> item.entry().equals(folder)).findFirst()
                    .orElseThrow(() -> new IOException("exFAT directory entry changed"));
            var ancestorClusters = new HashSet<>(parent.clusters());
            for (long cluster : directory.clusters()) {
                if (ancestorClusters.contains(cluster)) throw new IOException("Overlapping exFAT directories");
            }
        }
        long tail = directory.clusters().get(directory.clusters().size() - 1);
        Allocation allocation = folder != null && folder.contiguous() ? allocateAdjacent(tail + 1, 1) : null;
        if (allocation == null) allocation = allocate(1, directory, true);
        writeNew(allocation, true, null);
        long cluster = allocation.clusters().get(0);
        boolean contiguous = folder != null && folder.contiguous() && cluster == tail + 1;
        if (!contiguous) {
            if (folder != null && folder.contiguous()) {
                for (int i = 1; i < directory.clusters().size(); i++) {
                    putFat(directory.clusters().get(i - 1), directory.clusters().get(i));
                }
            }
            putFat(cluster, END);
            putFat(tail, cluster);
        }
        if (folder == null) {
            systemClusters.add(cluster);
            return null;
        }
        long length = folder.size() + clusterBytes;
        byte[] set = entrySet(member, folder.name(), true, length, length, folder.cluster(), contiguous, false);
        writeEntrySet(parent, member.start(), set);
        return new FatRoot.Entry(folder.name(), true, length, folder.cluster(), contiguous, length, folder.readOnly());
    }

    private void writeEntrySet(Directory directory, int start, byte[] set)
            throws IOException, GeneralSecurityException {
        for (int i = 0; i < set.length / 32; i++) {
            Slot slot = directory.slots().get(start + i);
            System.arraycopy(set, i * 32, page(slot.sector()), slot.offset(), 32);
        }
    }

    private void retire(Directory parent, Member member) throws IOException, GeneralSecurityException {
        for (int i = 0; i < member.set().length / 32; i++) {
            Slot slot = parent.slots().get(member.start() + i);
            page(slot.sector())[slot.offset()] &= 0x7f;
        }
    }

    private Allocation allocate(int count, Directory parent, boolean directory)
            throws IOException, GeneralSecurityException {
        if (count == 0) return new Allocation(List.of(), false);
        if (directory && geometry.perCluster() > DIRECTORY_LIMIT) {
            throw new IOException("exFAT directory cluster exceeds edit limit");
        }
        var excluded = new HashSet<>(parent.clusters());
        var free = new ArrayList<Long>(count);
        int run = 0;
        long currentSector = -1;
        byte[] data = null;
        try {
            for (long cluster = 2; cluster <= geometry.clusters() + 1 && cluster - 2 < ALLOCATION_SCAN_LIMIT; cluster++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                long sector = bitmapSector(cluster);
                if (currentSector != sector) {
                    if (data != null) Arrays.fill(data, (byte) 0);
                    data = read(sector);
                    currentSector = sector;
                }
                if ((data[bitmapOffset(cluster)] & bit(cluster)) != 0 || systemClusters.contains(cluster)
                        || excluded.contains(cluster)) {
                    run = 0;
                    continue;
                }
                if (free.size() < count) free.add(cluster);
                if (++run == count) {
                    var contiguous = new ArrayList<Long>(count);
                    for (long i = cluster + 1 - count; i <= cluster; i++) contiguous.add(i);
                    return new Allocation(contiguous, true);
                }
                if (free.size() == count && run < count) {
                    return new Allocation(free, false);
                }
            }
        } finally { if (data != null) Arrays.fill(data, (byte) 0); }
        throw new IOException("No exFAT space available within allocation scan limit");
    }

    private void writeNew(Allocation allocation, boolean directory, byte[] content)
            throws IOException, GeneralSecurityException {
        writeData(allocation, directory, content);
        for (long cluster : allocation.clusters()) setAllocated(cluster, true);
        if (!allocation.contiguous()) writeFatChain(allocation.clusters());
    }

    private void writeData(Allocation allocation, boolean directory, byte[] content)
            throws IOException, GeneralSecurityException {
        int size = directory ? clusterBytes : content.length;
        int position = 0;
        for (long cluster : allocation.clusters()) {
            long first = firstSector(cluster);
            for (int i = 0; i < geometry.perCluster() && position < size; i++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                byte[] data = page(first + i);
                Arrays.fill(data, (byte) 0);
                int count = Math.min(512, size - position);
                if (!directory) System.arraycopy(content, position, data, 0, count);
                position += count;
            }
        }
    }

    private Allocation resizeAllocation(FatRoot.Entry entry, Directory parent, int count)
            throws IOException, GeneralSecurityException {
        var previous = fileClusters(entry);
        for (long cluster : previous) {
            rejectMetadataCluster(cluster, parent);
            verifyAllocated(cluster);
        }
        int retained = Math.min(previous.size(), count);
        var clusters = new ArrayList<>(previous.subList(0, retained));
        if (count > retained) {
            Allocation extra = retained > 0 && entry.contiguous()
                    ? allocateAdjacent(clusters.get(retained - 1) + 1, count - retained) : null;
            if (extra == null) extra = allocate(count - retained, parent, false);
            for (long cluster : extra.clusters()) setAllocated(cluster, true);
            clusters.addAll(extra.clusters());
        }
        boolean contiguous = !clusters.isEmpty();
        for (int i = 1; i < clusters.size(); i++) {
            if (clusters.get(i) != clusters.get(i - 1) + 1) {
                contiguous = false;
                break;
            }
        }
        if (!contiguous) writeFatChain(clusters);
        for (int i = retained; i < previous.size(); i++) {
            long cluster = previous.get(i);
            setAllocated(cluster, false);
            if (!entry.contiguous()) putFat(cluster, 0);
        }
        return new Allocation(clusters, contiguous);
    }

    private void writeFatChain(List<Long> clusters) throws IOException, GeneralSecurityException {
        for (int i = 0; i < clusters.size(); i++) {
            putFat(clusters.get(i), i + 1 == clusters.size() ? END : clusters.get(i + 1));
        }
    }

    private List<Long> fileClusters(FatRoot.Entry entry) throws IOException, GeneralSecurityException {
        if (entry.size() == 0) {
            if (entry.cluster() != 0) throw new IOException("Invalid empty exFAT file");
            return List.of();
        }
        return chain(entry.cluster(), entry.size(), entry.contiguous(), 1_048_576);
    }

    private void release(FatRoot.Entry entry, Directory parent) throws IOException, GeneralSecurityException {
        for (long cluster : fileClusters(entry)) {
            rejectMetadataCluster(cluster, parent);
            setAllocated(cluster, false);
            if (!entry.contiguous()) putFat(cluster, 0);
        }
    }

    private void rejectMetadataCluster(long cluster, Directory parent) throws IOException {
        if (systemClusters.contains(cluster) || parent.clusters().contains(cluster)) {
            throw new IOException("Entry overlaps exFAT metadata");
        }
    }

    private void verifyAllocated(long cluster) throws IOException, GeneralSecurityException {
        if (!isAllocated(cluster)) throw new IOException("Invalid exFAT allocation");
    }

    private Allocation allocateAdjacent(long start, int count) throws IOException, GeneralSecurityException {
        if (start + count - 1 > geometry.clusters() + 1) return null;
        var clusters = new ArrayList<Long>(count);
        for (long cluster = start; cluster < start + count; cluster++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
            if (systemClusters.contains(cluster) || isAllocated(cluster)) return null;
            clusters.add(cluster);
        }
        return new Allocation(clusters, true);
    }

    private boolean isAllocated(long cluster) throws IOException, GeneralSecurityException {
        byte[] data = read(bitmapSector(cluster));
        try {
            return (data[bitmapOffset(cluster)] & bit(cluster)) != 0;
        } finally { Arrays.fill(data, (byte) 0); }
    }

    private void putFat(long cluster, long next) throws IOException, GeneralSecurityException {
        long offset = cluster * 4;
        fields(page(geometry.fatStart() + offset / 512)).putInt((int) (offset % 512), (int) next);
    }

    private void setAllocated(long cluster, boolean allocated) throws IOException, GeneralSecurityException {
        byte[] data = page(bitmapSector(cluster));
        int offset = bitmapOffset(cluster);
        int mask = bit(cluster);
        if (allocated == ((data[offset] & mask) != 0)) throw new IOException("Inconsistent exFAT allocation bitmap");
        if (allocated) data[offset] |= (byte) mask;
        else data[offset] &= (byte) ~mask;
        page(0)[112] = (byte) 0xff;
        page(backupBoot)[112] = (byte) 0xff;
    }

    private long bitmapSector(long cluster) throws IOException {
        long index = (cluster - 2) / 4096;
        return firstSector(bitmap.get((int) (index / geometry.perCluster()))) + index % geometry.perCluster();
    }

    private static int bitmapOffset(long cluster) { return (int) ((cluster - 2) / 8 % 512); }
    private static int bit(long cluster) { return 1 << (int) ((cluster - 2) % 8); }

    private byte[] entrySet(Member existing, String name, boolean directory, long length, long initialized,
            long first, boolean contiguous, boolean changedContent) {
        int count = 2 + (name.length() + 14) / 15;
        byte[] result = new byte[count * 32];
        ByteBuffer fields = fields(result);
        if (existing != null) System.arraycopy(existing.set(), 0, result, 0, 64);
        else {
            result[0] = (byte) 0x85;
            result[32] = (byte) 0xc0;
            fields.putShort(4, (short) (directory ? 0x10 : 0x20));
            int now = dosTimestamp();
            fields.putInt(8, now).putInt(12, now).putInt(16, now);
        }
        if (changedContent && existing != null) {
            fields.putShort(4, (short) (fields.getShort(4) | 0x20));
            fields.putInt(12, dosTimestamp());
            result[21] = 0;
            result[23] = 0;
        }
        result[1] = (byte) (count - 1);
        result[33] = (byte) (contiguous && length != 0 ? 3 : 1);
        result[35] = (byte) name.length();
        fields.putShort(36, (short) nameHash(name)).putLong(40, initialized)
                .putInt(52, (int) first).putLong(56, length);
        for (int i = 0; i < name.length(); i++) {
            int offset = (2 + i / 15) * 32;
            result[offset] = (byte) 0xc1;
            fields.putChar(offset + 2 + 2 * (i % 15), name.charAt(i));
        }
        fields.putShort(2, (short) ExFat.entryChecksum(result, result.length));
        return result;
    }

    private static int dosTimestamp() {
        var now = java.time.LocalDateTime.now();
        return (Math.max(1980, Math.min(2107, now.getYear())) - 1980) << 25
                | now.getMonthValue() << 21 | now.getDayOfMonth() << 16
                | now.getHour() << 11 | now.getMinute() << 5 | now.getSecond() / 2;
    }

    private boolean equalNames(String first, String second) {
        if (first.length() != second.length()) return false;
        for (int i = 0; i < first.length(); i++) {
            if (uppercase[first.charAt(i)] != uppercase[second.charAt(i)]) return false;
        }
        return true;
    }

    private int nameHash(String name) {
        int hash = 0;
        for (int i = 0; i < name.length(); i++) {
            char value = uppercase[name.charAt(i)];
            hash = ExFat.rotateAdd(hash, value & 255);
            hash = ExFat.rotateAdd(hash, value >>> 8);
        }
        return hash;
    }

    private static void validateName(String name) throws IOException {
        if (name.isEmpty() || name.length() > 255 || name.endsWith(".") || name.endsWith(" ")) {
            throw new IOException("Invalid exFAT name");
        }
        for (int i = 0; i < name.length(); i++) {
            char value = name.charAt(i);
            if (value < 32 || "\"*/:<>?\\|".indexOf(value) >= 0) throw new IOException("Invalid exFAT name");
        }
        if (!java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(name)) throw new IOException("Invalid Unicode name");
    }

    private long firstSector(long cluster) {
        return geometry.dataStart() + (cluster - 2) * geometry.perCluster();
    }

    private byte[] read(long sector) throws IOException, GeneralSecurityException {
        byte[] pending = changes.get(sector);
        return pending == null ? source.read(sector) : pending.clone();
    }

    private byte[] page(long sector) throws IOException, GeneralSecurityException {
        byte[] pending = changes.get(sector);
        if (pending != null) return pending;
        byte[] data = source.read(sector);
        changes.put(sector, data);
        return data;
    }

    private static ByteBuffer fields(byte[] data) { return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN); }
    private static long unsignedInt(ByteBuffer buffer, int offset) { return Integer.toUnsignedLong(buffer.getInt(offset)); }

    @Override public void close() {
        for (byte[] page : changes.values()) Arrays.fill(page, (byte) 0);
        changes.clear();
    }
}
