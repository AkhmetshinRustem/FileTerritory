package org.fileterritory.android;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/** Reads exFAT directory entry sets from the decrypted sector source. */
final class ExFat {
    private static final int SECTOR_LIMIT = 4096;
    private static final int ENTRY_LIMIT = 4096;

    static boolean matches(byte[] boot) {
        return boot[510] == 0x55 && boot[511] == (byte) 0xaa
                && new String(boot, 3, 8, java.nio.charset.StandardCharsets.US_ASCII).equals("EXFAT   ");
    }

    static FatRoot.Geometry geometry(byte[] boot, long volumeSectors) throws IOException {
        ByteBuffer fields = littleEndian(boot);
        int sectorShift = Byte.toUnsignedInt(boot[108]);
        int clusterShift = Byte.toUnsignedInt(boot[109]);
        int fatCount = Byte.toUnsignedInt(boot[110]);
        int active = Short.toUnsignedInt(fields.getShort(106)) & 1;
        if (sectorShift < 9 || sectorShift > 12 || clusterShift > 25 - sectorShift
                || fatCount < 1 || fatCount > 2 || active >= fatCount
                || Byte.toUnsignedInt(boot[105]) != 1) throw new IOException("Unsupported exFAT layout");
        int units = 1 << (sectorShift - 9);
        int clusterSectors = 1 << (clusterShift + sectorShift - 9);
        long length = fields.getLong(72);
        long fatStart = u32(fields, 80) * units;
        long fatLength = u32(fields, 84) * units;
        long dataStart = u32(fields, 88) * units;
        long clusters = u32(fields, 92);
        long root = u32(fields, 96);
        if (length <= 0 || length > volumeSectors / units || fatStart < 24L * units || fatLength == 0
                || fatStart + fatLength * fatCount > dataStart || dataStart > length * units
                || clusters == 0 || clusters > 0xffffffeeL || clusters > (length * units - dataStart) / clusterSectors
                || (clusters + 2) * 4 > fatLength * 512 || root < 2 || root > clusters + 1) {
            throw new IOException("Invalid exFAT geometry");
        }
        return new FatRoot.Geometry("exFAT", false, clusterSectors, 0, 0, 0, dataStart,
                clusters, fatStart + active * fatLength, fatLength, root);
    }

    static FatRoot.Listing list(byte[] boot, long volumeSectors, FatRoot.Sectors sectors,
            FatRoot.Entry folder) throws IOException, GeneralSecurityException {
        FatRoot.Geometry geometry = geometry(boot, volumeSectors);
        long cluster = folder == null ? geometry.rootCluster() : folder.cluster();
        boolean contiguous = folder != null && folder.contiguous();
        long remaining = folder == null ? Long.MAX_VALUE : folder.size() / 512;
        if (folder != null && (!folder.directory() || folder.size() <= 0 || folder.size() % 512 != 0)) {
            throw new IOException("Invalid directory length");
        }
        HashSet<Long> visited = new HashSet<>();
        Parser parser = new Parser(geometry.clusters());
        int read = 0;
        while (remaining > 0) {
            long first = geometry.firstSector(cluster, visited);
            for (int i = 0; i < geometry.perCluster() && remaining > 0; i++, remaining--) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                if (++read > SECTOR_LIMIT) return parser.result(true);
                byte[] data = sectors.read(first + i);
                try {
                    if (parser.scan(data)) return parser.result(parser.truncated);
                } finally {
                    Arrays.fill(data, (byte) 0);
                }
            }
            if (remaining == 0) break;
            cluster = contiguous ? cluster + 1 : geometry.next(cluster, sectors);
            if (cluster == 0xffffffffL) {
                if (folder != null) throw new IOException("Truncated exFAT directory");
                break;
            }
        }
        return parser.result(false);
    }

    private static final class Parser {
        private final ArrayList<FatRoot.Entry> entries = new ArrayList<>();
        private final byte[] set = new byte[19 * 32];
        private final long clusters;
        private int total, read;
        private boolean truncated;

        Parser(long clusters) { this.clusters = clusters; }

        boolean scan(byte[] data) {
            for (int start = 0; start < data.length; start += 32) {
                int type = Byte.toUnsignedInt(data[start]);
                if (type == 0) return true;
                if (type == 0x85) {
                    total = Byte.toUnsignedInt(data[start + 1]) + 1;
                    read = 0;
                    if (total < 3 || total > 19) { total = 0; continue; }
                }
                if (total == 0) continue;
                System.arraycopy(data, start, set, read++ * 32, 32);
                if (read == total) {
                    FatRoot.Entry entry = parse();
                    total = 0;
                    if (entry != null) {
                        if (entries.size() >= ENTRY_LIMIT) { truncated = true; return true; }
                        entries.add(entry);
                    }
                }
            }
            return false;
        }

        private FatRoot.Entry parse() {
            ByteBuffer fields = littleEndian(set);
            int checksum = entryChecksum(set, total * 32);
            if (checksum != Short.toUnsignedInt(fields.getShort(2)) || set[32] != (byte) 0xc0) return null;
            int length = Byte.toUnsignedInt(set[35]);
            if (length == 0 || total != 2 + (length + 14) / 15) return null;
            StringBuilder name = new StringBuilder(length);
            for (int i = 2; i < total; i++) {
                if (set[i * 32] != (byte) 0xc1) return null;
                for (int j = 0; j < 15 && name.length() < length; j++) {
                    char ch = fields.getChar(i * 32 + 2 + 2 * j);
                    if (ch < 32 || ch == '/' || ch == '\\') return null;
                    name.append(ch);
                }
            }
            long initialized = fields.getLong(40);
            long cluster = u32(fields, 52);
            long size = fields.getLong(56);
            boolean directory = (fields.getShort(4) & 16) != 0;
            boolean contiguous = (set[33] & 2) != 0;
            if (initialized < 0 || size < initialized || (size > 0 && (cluster < 2 || cluster > clusters + 1))
                    || (directory && (size == 0 || size != initialized))) return null;
            return new FatRoot.Entry(name.toString(), directory, size, cluster, contiguous, initialized,
                    (fields.getShort(4) & 1) != 0);
        }

        FatRoot.Listing result(boolean limited) {
            Arrays.fill(set, (byte) 0);
            return new FatRoot.Listing("exFAT", List.copyOf(entries), limited);
        }
    }

    static FatRoot.Entry parseEntrySet(byte[] set, long clusters) {
        Parser parser = new Parser(clusters);
        parser.total = set.length / 32;
        System.arraycopy(set, 0, parser.set, 0, set.length);
        FatRoot.Entry entry = parser.parse();
        Arrays.fill(parser.set, (byte) 0);
        return entry;
    }

    static int entryChecksum(byte[] set, int length) {
        int checksum = 0;
        for (int i = 0; i < length; i++) {
            if (i != 2 && i != 3) checksum = rotateAdd(checksum, Byte.toUnsignedInt(set[i]));
        }
        return checksum;
    }

    static int rotateAdd(int value, int next) {
        return (((value & 1) << 15) + (value >>> 1) + next) & 0xffff;
    }

    private static ByteBuffer littleEndian(byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static long u32(ByteBuffer buffer, int offset) {
        return Integer.toUnsignedLong(buffer.getInt(offset));
    }

    private ExFat() {}
}
