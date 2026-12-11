package org.fileterritory.android;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.*;

/** Prepares FAT32 directory and allocation table updates before encrypted sectors are written. */
final class Fat32DirectoryEdit implements AutoCloseable {
    private static final long END = 0x0fffffffL;
    private static final long END_MIN = 0x0ffffff8L;
    private final byte[] boot;
    private final FatRoot.Geometry geometry;
    private final FatRoot.Sectors source;
    private final Map<Long, byte[]> pages = new HashMap<>();
    private final LinkedHashMap<Long, byte[]> changed = new LinkedHashMap<>();
    private record Slot(long sector, int offset) {}
    private record Member(FatRoot.Entry entry, List<Slot> slots) {}

    Fat32DirectoryEdit(byte[] boot, FatRoot.Geometry geometry, FatRoot.Sectors source) {
        this.boot = boot;
        this.geometry = geometry;
        this.source = source;
    }

    Map<Long, byte[]> changes() { return changed; }

    void apply(FatRoot.Entry folder, FatRoot.Entry entry, String name, boolean directory, byte[] content)
            throws IOException, GeneralSecurityException {
        long parent = folder == null ? geometry.rootCluster() : folder.cluster();
        var slots = directorySlots(parent);
        var members = members(slots);
        Member original = null;
        for (Member member : members) {
            if (entry != null && entry.equals(member.entry())) {
                if (original != null) throw new IOException("Duplicate source entry");
                original = member;
            } else if (name != null && name.equalsIgnoreCase(member.entry().name())) {
                throw new IOException("Name already exists");
            }
        }
        if (entry != null && original == null) throw new IOException("Source entry changed");
        if (name == null) {
            if (original == null) throw new IOException("Missing source entry");
            if (entry.directory() && !members(directorySlots(entry.cluster())).isEmpty()) {
                throw new IOException("Directory is not empty");
            }
            var chain = entry.cluster() == 0 && !entry.directory() && entry.size() == 0
                    ? List.<Long>of() : chain(entry.cluster(), 65536);
            if ((!entry.directory() && chain.size() != (entry.size() + geometry.perCluster() * 512L - 1)
                    / (geometry.perCluster() * 512L)) || chain.contains(parent)) {
                throw new IOException("Invalid allocation chain");
            }
            var allocated = new HashSet<>(chain);
            for (Member member : members) {
                if (member != original && allocated.contains(member.entry().cluster())) {
                    throw new IOException("Allocation is shared with another entry");
                }
            }
            for (Slot slot : original.slots()) markDeleted(slot);
            for (long cluster : chain) writeFat(cluster, 0);
            if (!chain.isEmpty()) invalidateFreeCount();
            return;
        }

        validateName(name);
        if (entry != null && entry.name().equals(name)) return;
        byte[] shortEntry = original == null ? new byte[32]
                : bytes(original.slots().get(original.slots().size() - 1));
        var alias = uniqueAlias(slots, original, name);
        System.arraycopy(alias, 0, shortEntry, 0, alias.length);
        shortEntry[12] = 0;
        var records = longName(name, alias);
        records.add(shortEntry);
        int first = freeRun(slots, original, records.size());
        while (first < 0) {
            extendDirectory(parent, slots);
            first = freeRun(slots, original, records.size());
        }
        if (original == null) {
            shortEntry[11] = (byte) (directory ? 16 : 32);
            var today = java.time.LocalDate.now();
            int date = (Math.max(0, Math.min(127, today.getYear() - 1980)) << 9)
                    | (today.getMonthValue() << 5) | today.getDayOfMonth();
            shortEntry[24] = (byte) date;
            shortEntry[25] = (byte) (date >>> 8);
            if (directory) putCluster(shortEntry, allocateDirectory(parent));
            else if (content != null && content.length != 0) {
                putCluster(shortEntry, allocateFile(content));
                le(shortEntry).putInt(28, content.length);
            }
        }
        if (original != null) for (Slot slot : original.slots()) markDeleted(slot);
        boolean passedEnd = false;
        for (int i = 0; i < records.size(); i++) {
            Slot at = slots.get(first + i);
            passedEnd |= firstByte(at) == 0;
            write(at, records.get(i));
        }
        int end = first + records.size();
        if (passedEnd && end < slots.size()) setFirst(slots.get(end), 0);
    }

    FatRoot.Entry resize(FatRoot.Entry folder, FatRoot.Entry entry, byte[] content)
            throws IOException, GeneralSecurityException {
        long parent = folder == null ? geometry.rootCluster() : folder.cluster();
        var listing = members(directorySlots(parent));
        Member sourceEntry = null;
        for (Member member : listing) if (member.entry().equals(entry)) {
            if (sourceEntry != null) throw new IOException("Duplicate source entry");
            sourceEntry = member;
        }
        if (sourceEntry == null || entry.directory() || entry.readOnly()) throw new IOException("Source entry changed");
        int clusterBytes = geometry.perCluster() * 512;
        int oldCount = (int) ((entry.size() + clusterBytes - 1) / clusterBytes);
        int required = (content.length + clusterBytes - 1) / clusterBytes;
        var clusters = new ArrayList<>(entry.cluster() == 0 ? List.<Long>of() : chain(entry.cluster(), 65536));
        if (clusters.size() != oldCount || clusters.contains(parent)) throw new IOException("Invalid allocation chain");
        var used = new HashSet<>(clusters);
        for (var member : listing) {
            if (member != sourceEntry && used.contains(member.entry().cluster())) {
                throw new IOException("Allocation is shared with another entry");
            }
        }
        long next = 2;
        while (clusters.size() < required) {
            long cluster = findFree(next);
            clusters.add(cluster);
            next = cluster + 1;
        }
        int position = 0;
        for (int i = 0; i < required; i++) {
            long sector = geometry.dataStart() + (clusters.get(i) - 2) * geometry.perCluster();
            for (int part = 0; part < geometry.perCluster() && position < content.length; part++) {
                byte[] page = change(sector + part);
                int length = Math.min(512, content.length - position);
                System.arraycopy(content, position, page, 0, length);
                position += length;
            }
        }
        long first = required == 0 ? 0 : clusters.get(0);
        Slot slot = sourceEntry.slots().get(sourceEntry.slots().size() - 1);
        byte[] record = bytes(slot);
        putCluster(record, first);
        le(record).putInt(28, content.length);
        if (required > oldCount) {
            for (int i = Math.max(0, oldCount - 1); i < required; i++) {
                writeFat(clusters.get(i), i + 1 == required ? END : clusters.get(i + 1));
            }
        }
        write(slot, record);
        if (required < oldCount) {
            if (required > 0) writeFat(clusters.get(required - 1), END);
            for (int i = required; i < oldCount; i++) writeFat(clusters.get(i), 0);
        }
        if (required != oldCount) invalidateFreeCount();
        return new FatRoot.Entry(entry.name(), false, content.length, first);
    }

    private void extendDirectory(long parent, List<Slot> slots) throws IOException, GeneralSecurityException {
        var existing = chain(parent, 4096);
        long cluster = findFree(2);
        for (long unusable : existing) {
            if (cluster == unusable) throw new IOException("Invalid directory allocation");
        }
        long sector = geometry.dataStart() + (cluster - 2) * geometry.perCluster();
        for (int part = 0; part < geometry.perCluster(); part++) {
            Arrays.fill(change(sector + part), (byte) 0);
            for (int offset = 0; offset < 512; offset += 32) slots.add(new Slot(sector + part, offset));
        }
        writeFat(cluster, END);
        writeFat(existing.get(existing.size() - 1), cluster);
        invalidateFreeCount();
    }

    private List<Long> chain(long start, int limit) throws IOException, GeneralSecurityException {
        var result = new ArrayList<Long>();
        var seen = new HashSet<Long>();
        long cluster = start;
        do {
            geometry.firstSector(cluster, seen);
            if (result.size() >= limit) throw new IOException("FAT chain limit");
            result.add(cluster);
            cluster = geometry.next(cluster, sector -> page(sector).clone());
        } while (cluster < END_MIN);
        return result;
    }

    private List<Slot> directorySlots(long parent) throws IOException, GeneralSecurityException {
        var slots = new ArrayList<Slot>();
        for (long cluster : chain(parent, 4096)) {
            long sector = geometry.dataStart() + (cluster - 2) * geometry.perCluster();
            for (int n = 0; n < geometry.perCluster(); n++) {
                if (slots.size() >= 65_536) throw new IOException("FAT directory limit");
                for (int offset = 0; offset < 512; offset += 32) slots.add(new Slot(sector + n, offset));
            }
        }
        return slots;
    }

    private List<Member> members(List<Slot> slots) throws IOException, GeneralSecurityException {
        var parser = new FatRoot.Directory(true);
        var result = new ArrayList<Member>();
        var prefix = new ArrayList<Slot>();
        for (Slot slot : slots) {
            byte[] record = bytes(slot);
            int attr = Byte.toUnsignedInt(record[11]);
            int first = Byte.toUnsignedInt(record[0]);
            if (first == 0) break;
            int count = parser.entries.size();
            if (parser.scan(record, 1)) throw new IOException("FAT directory limit");
            if (attr == 15 && first != 0xe5) {
                if ((first & 64) != 0) prefix.clear();
                prefix.add(slot);
            } else {
                if (parser.entries.size() != count) {
                    prefix.add(slot);
                    result.add(new Member(parser.entries.get(count), List.copyOf(prefix)));
                }
                prefix.clear();
            }
        }
        return result;
    }

    private int freeRun(List<Slot> slots, Member original, int count) throws IOException, GeneralSecurityException {
        int run = 0;
        boolean end = false;
        for (int i = 0; i < slots.size(); i++) {
            Slot slot = slots.get(i);
            int value = firstByte(slot);
            end |= value == 0;
            if (end || value == 0xe5 || (original != null && original.slots().contains(slot))) {
                if (++run == count) return i + 1 - count;
            } else run = 0;
        }
        return -1;
    }

    private byte[] uniqueAlias(List<Slot> slots, Member original, String name) throws IOException, GeneralSecurityException {
        var occupied = new HashSet<String>();
        for (Slot slot : slots) {
            var data = page(slot.sector());
            int first = Byte.toUnsignedInt(data[slot.offset()]);
            if (first == 0) break;
            if (first != 0xe5 && data[slot.offset() + 11] != 15
                    && (original == null || !original.slots().contains(slot))) {
                occupied.add(new String(data, slot.offset(), 11, StandardCharsets.ISO_8859_1).toUpperCase(Locale.ROOT));
            }
        }
        int dot = name.lastIndexOf('.');
        String base = sanitize(dot <= 0 ? name : name.substring(0, dot), 8);
        String ext = sanitize(dot <= 0 ? "" : name.substring(dot + 1), 3);
        for (int i = 1; i < 1_000_000; i++) {
            String suffix = "~" + i;
            String alias = (base.isEmpty() ? "_" : base);
            alias = alias.substring(0, Math.min(alias.length(), 8 - suffix.length())) + suffix;
            alias = (alias + "        ").substring(0, 8) + (ext + "   ").substring(0, 3);
            if (!occupied.contains(alias)) return alias.getBytes(StandardCharsets.US_ASCII);
        }
        throw new IOException("No available FAT alias");
    }

    private static String sanitize(String value, int limit) {
        var result = new StringBuilder(limit);
        for (char c : value.toUpperCase(Locale.ROOT).toCharArray()) {
            if (result.length() == limit) break;
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') result.append(c);
        }
        return result.toString();
    }

    private static ArrayList<byte[]> longName(String name, byte[] alias) {
        var result = new ArrayList<byte[]>();
        int sum = 0;
        for (byte c : alias) sum = (((sum & 1) << 7) + (sum >>> 1) + Byte.toUnsignedInt(c)) & 255;
        int count = (name.length() + 12) / 13;
        for (int ordinal = count; ordinal > 0; ordinal--) {
            var row = new byte[32];
            row[0] = (byte) (ordinal | (ordinal == count ? 64 : 0));
            row[11] = 15;
            row[13] = (byte) sum;
            for (int j = 0; j < 13; j++) {
                int pos = (ordinal - 1) * 13 + j;
                int c = pos < name.length() ? name.charAt(pos) : pos == name.length() ? 0 : 0xffff;
                int offset = FatRoot.LONG_NAME_OFFSETS[j];
                row[offset] = (byte) c;
                row[offset+1] = (byte) (c >>> 8);
            }
            result.add(row);
        }
        return result;
    }

    private static void validateName(String name) throws IOException {
        if (name.isEmpty() || name.length() > 255 || name.endsWith(".") || name.endsWith(" ")) {
            throw new IOException("Invalid FAT name");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 32 || c == 0xffff || c == 34 || c == 92 || "/:*?<>|".indexOf(c) >= 0) {
                throw new IOException("Invalid FAT name");
            }
        }
    }

    private long allocateDirectory(long parent) throws IOException, GeneralSecurityException {
        long cluster = findFree(2);
        long sector = geometry.dataStart() + (cluster - 2) * geometry.perCluster();
        for (int i = 0; i < geometry.perCluster(); i++) Arrays.fill(change(sector + i), (byte) 0);
        write(new Slot(sector, 0), dot(false, cluster));
        write(new Slot(sector, 32), dot(true, parent == geometry.rootCluster() ? 0 : parent));
        writeFat(cluster, END);
        invalidateFreeCount();
        return cluster;
    }

    private long findFree(long cluster) throws IOException, GeneralSecurityException {
        while (cluster <= geometry.clusters() + 1 && fatValue(cluster) != 0) cluster++;
        if (cluster > geometry.clusters() + 1) throw new IOException("Container is full");
        return cluster;
    }

    private long allocateFile(byte[] content) throws IOException, GeneralSecurityException {
        var clusters = new ArrayList<Long>();
        long next = 2;
        int position = 0;
        while (position < content.length) {
            long cluster = findFree(next);
            clusters.add(cluster);
            next = cluster + 1;
            long sector = geometry.dataStart() + (cluster - 2) * geometry.perCluster();
            for (int i = 0; i < geometry.perCluster(); i++) {
                byte[] sectorBytes = change(sector + i);
                Arrays.fill(sectorBytes, (byte) 0);
                int length = Math.min(512, content.length - position);
                System.arraycopy(content, position, sectorBytes, 0, length);
                position += length;
            }
        }
        for (int i = 0; i < clusters.size(); i++) {
            writeFat(clusters.get(i), i + 1 == clusters.size() ? END : clusters.get(i + 1));
        }
        invalidateFreeCount();
        return clusters.get(0);
    }

    private static byte[] dot(boolean parent, long cluster) {
        byte[] entry = new byte[32];
        Arrays.fill(entry, 0, 11, (byte) ' ');
        entry[0] = '.';
        if (parent) entry[1] = '.';
        entry[11] = 16;
        putCluster(entry, cluster);
        return entry;
    }

    private static void putCluster(byte[] record, long cluster) {
        var header = le(record);
        header.putShort(20, (short) (cluster >>> 16));
        header.putShort(26, (short) cluster);
    }

    private long fatValue(long cluster) throws IOException, GeneralSecurityException {
        long offset = cluster * 4;
        if (offset / 512 >= geometry.fatSectors()) throw new IOException("Invalid FAT address");
        return le(page(geometry.fatStart() + offset / 512)).getInt((int)(offset % 512)) & 0x0fffffffL;
    }

    private void writeFat(long cluster, long value) throws IOException, GeneralSecurityException {
        long offset = cluster * 4;
        long original = fatValue(cluster);
        int count = (boot[40] & 128) == 0 ? Byte.toUnsignedInt(boot[16]) : 1;
        for (int copy = 0; copy < count; copy++) {
            var row = le(change(geometry.fatStart() + copy * geometry.fatSectors() + offset / 512));
            int index = (int) (offset % 512);
            int previous = row.getInt(index);
            if ((previous & 0x0fffffffL) != original) throw new IOException("FAT mirrors differ");
            row.putInt(index, (previous & 0xf0000000) | (int)value);
        }
    }

    private void invalidateFreeCount() throws IOException, GeneralSecurityException {
        int reserved = Short.toUnsignedInt(le(boot).getShort(14));
        int info = Short.toUnsignedInt(le(boot).getShort(48));
        int backup = Short.toUnsignedInt(le(boot).getShort(50));
        if (info > 0 && info < reserved) clearFsInfo(info);
        if (backup > 0 && info > 0 && backup + info < reserved) clearFsInfo(backup + info);
    }

    private void clearFsInfo(int sector) throws IOException, GeneralSecurityException {
        var info = le(page(sector));
        if (info.getInt(0) == 0x41615252 && info.getInt(484) == 0x61417272 && info.getInt(508) == 0xaa550000) {
            le(change(sector)).putInt(488, -1).putInt(492, -1);
        }
    }

    private byte[] page(long sector) throws IOException, GeneralSecurityException {
        byte[] found = pages.get(sector);
        if (found == null) {
            if (pages.size() >= 16384 || Thread.currentThread().isInterrupted()) throw new IOException("FAT edit limit");
            found = source.read(sector);
            pages.put(sector, found);
        }
        return found;
    }

    private byte[] change(long sector) throws IOException, GeneralSecurityException {
        byte[] found = page(sector);
        changed.putIfAbsent(sector, found);
        return found;
    }

    private int firstByte(Slot slot) throws IOException, GeneralSecurityException {
        return Byte.toUnsignedInt(page(slot.sector())[slot.offset()]);
    }

    private byte[] bytes(Slot slot) throws IOException, GeneralSecurityException {
        return Arrays.copyOfRange(page(slot.sector()), slot.offset(), slot.offset() + 32);
    }

    private void write(Slot slot, byte[] record) throws IOException, GeneralSecurityException {
        System.arraycopy(record, 0, change(slot.sector()), slot.offset(), 32);
    }

    private void setFirst(Slot slot, int value) throws IOException, GeneralSecurityException {
        change(slot.sector())[slot.offset()] = (byte) value;
    }

    private void markDeleted(Slot slot) throws IOException, GeneralSecurityException { setFirst(slot, 0xe5); }
    private static ByteBuffer le(byte[] page) { return ByteBuffer.wrap(page).order(ByteOrder.LITTLE_ENDIAN); }

    @Override public void close() { for (byte[] page : pages.values()) Arrays.fill(page, (byte) 0); }
}
