package org.fileterritory.android;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.zip.CRC32;

/** Read-only inspection of standard file-hosted XTS volumes. */
final class ContainerHeader {
    record Result(long bytes, String filesystem, FatRoot.Listing root, boolean rootError, Session session, ContainerCipher cipher) {}

    interface Source extends java.io.Closeable {
        long size() throws IOException;
        void readFully(long offset, byte[] bytes) throws IOException;
    }

    static Source source(FileChannel file, java.io.Closeable owner) {
        return new Source() {
            @Override public long size() throws IOException { return file.size(); }
            @Override public void readFully(long offset, byte[] bytes) throws IOException {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    if (file.read(buffer, offset + buffer.position()) <= 0) throw new IOException("Short sector");
                }
            }
            @Override public void close() throws IOException { owner.close(); }
        };
    }

    static Result inspect(FileChannel file, java.io.Closeable owner, char[] password, byte[] mixedPassword, ContainerKdf profile, int pim, ContainerCipher algorithm, boolean backup, boolean hidden)
            throws IOException, GeneralSecurityException {
        return inspect(source(file, owner), password, mixedPassword, profile, pim, algorithm, backup, hidden);
    }

    static Result inspect(Source file, char[] password, byte[] mixedPassword, ContainerKdf profile, int pim, ContainerCipher algorithm, boolean backup, boolean hidden)
            throws IOException, GeneralSecurityException {
        if (algorithm != null && profile.trueCrypt && !algorithm.supportsTrueCrypt()) throw new GeneralSecurityException("Invalid TrueCrypt cipher");
        long length = file.size();
        if ((backup || hidden) && length < 262656) throw new IOException("No backup header area");
        long headerOffset = backup ? length - (hidden ? 65536 : 131072) : hidden ? 65536 : 0;
        byte[] header = read(file, headerOffset);
        byte[] salt = Arrays.copyOf(header, 64);

        byte[] key = null;
        byte[] boot = null;
        try {
            int keyBytes = algorithm == null ? 192 : algorithm.keyBytes();
            key = mixedPassword == null ? profile.derive(password, salt, pim, keyBytes)
                    : profile.deriveBytes(mixedPassword, salt, pim, keyBytes);
            ContainerCipher chosen = decryptHeader(header, key, profile, algorithm);
            ByteBuffer fields = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN);
            int version = Short.toUnsignedInt(fields.getShort(68));
            long start = fields.getLong(108);
            long size = fields.getLong(100);
            long hiddenSize = fields.getLong(92);
            if (version < 4 || version > 5 || (hidden ? hiddenSize != size : hiddenSize != 0)
                    || fields.getInt(124) != 0 || (version == 5 && fields.getInt(128) != 512)
                    || (hidden ? start < 131072 : start != 131072) || start % 512 != 0
                    || size != fields.getLong(116) || size < 512
                    || size % 512 != 0 || size > length - start || ((backup || hidden) && size > length - 131072 - start)) {
                throw new GeneralSecurityException("Unsupported volume layout");
            }
            boot = read(file, start);
            ContainerCipher.Decryptor dataCipher = chosen.decryptor(header, 256);
            dataCipher.decrypt(boot, 0, start / 512);
            String filesystem = filesystem(boot);
            FatRoot.Listing root = null;
            boolean rootError = false;
            Ntfs ntfs = null;
            try {
                FatRoot.Sectors sectors = sector -> {
                    if (sector < 0 || sector >= size / 512) throw new IOException("Sector outside volume");
                    long offset = start + sector * 512;
                    byte[] data = read(file, offset);
                    dataCipher.decrypt(data, 0, offset / 512);
                    return data;
                };
                if (Ntfs.matches(boot)) ntfs = Ntfs.open(boot, size / 512, sectors);
                root = ntfs == null ? listDirectory(boot, size / 512, sectors, null) : ntfs.list(null, sectors);
            } catch (IOException | GeneralSecurityException failure) {
                rootError = true;
            }
            Session session = root == null ? null : new Session(file, start, size,
                    Arrays.copyOfRange(header, 256, 256 + chosen.keyBytes()), boot.clone(), chosen, ntfs);
            return new Result(size, root == null ? filesystem : root.type(), root, rootError, session, chosen);
        } finally {

            Arrays.fill(header, (byte) 0);
            if (key != null) Arrays.fill(key, (byte) 0);
            if (boot != null) Arrays.fill(boot, (byte) 0);
        }
    }

    private static ContainerCipher decryptHeader(byte[] header, byte[] key, ContainerKdf profile,
            ContainerCipher algorithm) throws GeneralSecurityException {
        ContainerCipher[] candidates = algorithm == null ? ContainerCipher.values() : new ContainerCipher[]{algorithm};
        byte[] trial = new byte[header.length];
        int magic = profile.trueCrypt ? 0x54525545 : 0x56455241;
        try {
            for (ContainerCipher candidate : candidates) {
                if (profile.trueCrypt && !candidate.supportsTrueCrypt()) continue;
                System.arraycopy(header, 0, trial, 0, header.length);
                candidate.decryptor(key, 0).decrypt(trial, 64, 0);
                ByteBuffer fields = ByteBuffer.wrap(trial).order(ByteOrder.BIG_ENDIAN);
                if (fields.getInt(64) == magic && fields.getInt(72) == crc(trial, 256, 256)
                        && fields.getInt(252) == crc(trial, 64, 188)) {
                    System.arraycopy(trial, 64, header, 64, trial.length - 64);
                    return candidate;
                }
            }
            throw new GeneralSecurityException("Header does not match the selected profile");
        } finally {
            Arrays.fill(trial, (byte) 0);
        }
    }

    /** Owns the channel after a successful FAT inspection. */
    static final class Session {
        private final Source file;
        private final long start;
        private final long size;
        private final byte[] key;
        private final byte[] boot;
        private final ContainerCipher algorithm;
        private final Ntfs ntfs;
        private boolean closed;

        private Session(Source file, long start, long size, byte[] key, byte[] boot, ContainerCipher algorithm, Ntfs ntfs) {
            this.file = file;
            this.start = start;
            this.size = size;
            this.key = key;
            this.boot = boot;
            this.algorithm = algorithm;
            this.ntfs = ntfs;
        }

        FatRoot.Listing list(FatRoot.Entry folder) throws IOException, GeneralSecurityException {
            return withSectors((boot, sectors) -> ntfs == null ? listDirectory(boot, size / 512, sectors, folder)
                    : ntfs.list(folder, sectors));
        }

        byte[] readFile(FatRoot.Entry entry, int limit) throws IOException, GeneralSecurityException {
            return withSectors((boot, sectors) -> {
                if (ntfs == null) return FatRoot.readFile(boot, size / 512, sectors, entry, limit);
                try (VolumeFile file = ntfs.openFile(entry, sectors)) {
                    if (file.size() > limit) throw new IOException("NTFS file exceeds preview limit");
                    byte[] bytes = new byte[(int) file.size()];
                    boolean complete = false;
                    try {
                        if (bytes.length != 0 && file.readAt(0, bytes, 0, bytes.length, sectors) != bytes.length) {
                            throw new IOException("Incomplete NTFS stream");
                        }
                        complete = true;
                        return bytes;
                    } finally {
                        if (!complete) Arrays.fill(bytes, (byte) 0);
                    }
                }
            });
        }

        VolumeFile openRandomFile(FatRoot.Entry entry) throws IOException, GeneralSecurityException {
            return withSectors((boot, sectors) -> ntfs == null ? FatRoot.openRandomFile(boot, size / 512, entry)
                    : ntfs.openFile(entry, sectors));
        }

        Source openNestedSource(FatRoot.Entry entry, Runnable release) throws IOException, GeneralSecurityException {
            return new NestedSource(this, openRandomFile(entry), release);
        }

        int readMedia(VolumeFile media, long position, byte[] buffer, int offset, int count)
                throws IOException, GeneralSecurityException {
            return withSectors((boot, sectors) -> media.readAt(position, buffer, offset, count, sectors));
        }

        String sha256(FatRoot.Entry entry, java.util.function.BooleanSupplier cancelled)
                throws IOException, GeneralSecurityException {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            try (var sink = new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), digest)) {
                copyTo(entry, sink, cancelled);
            }
            return String.format(java.util.Locale.ROOT, "%064x", new java.math.BigInteger(1, digest.digest()));
        }

        void copyTo(FatRoot.Entry entry, java.io.OutputStream output) throws IOException, GeneralSecurityException {
            copyTo(entry, output, () -> false);
        }

        void copyTo(FatRoot.Entry entry, java.io.OutputStream output,
                java.util.function.BooleanSupplier cancelled) throws IOException, GeneralSecurityException {
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
            withSectors((boot, sectors) -> {
                VolumeFile input = ntfs == null ? FatRoot.openRandomFile(boot, size / 512, entry)
                        : ntfs.openFile(entry, sectors);
                byte[] buffer = new byte[65536];
                try (input) {
                    long position = 0;
                    while (position < input.size()) {
                        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                            throw new IOException("Cancelled");
                        }
                        int read = input.readAt(position, buffer, 0, buffer.length, sectors);
                        if (read <= 0) throw new IOException("Incomplete volume file");
                        output.write(buffer, 0, read);
                        position += read;
                    }
                } finally {
                    Arrays.fill(buffer, (byte) 0);
                }
                return null;
            });
        }

        private interface ReadOperation<T> {
            T read(byte[] boot, FatRoot.Sectors sectors) throws IOException, GeneralSecurityException;
        }

        private <T> T withSectors(ReadOperation<T> operation) throws IOException, GeneralSecurityException {
            byte[] workingKey;
            byte[] workingBoot;
            synchronized (this) {
                if (closed) throw new IOException("Container closed");
                workingKey = key.clone();
                workingBoot = boot.clone();
            }
            try {
                ContainerCipher.Decryptor xts = algorithm.decryptor(workingKey, 0);
                return operation.read(workingBoot, sector -> {
                    if (sector < 0 || sector >= size / 512) throw new IOException("Sector outside volume");
                    long offset = start + sector * 512;
                    byte[] data = read(file, offset);
                    xts.decrypt(data, 0, offset / 512);
                    return data;
                });
            } finally {
                Arrays.fill(workingKey, (byte) 0);
                Arrays.fill(workingBoot, (byte) 0);
            }
        }

        void close() {
            synchronized (this) {
                if (closed) return;
                closed = true;
                Arrays.fill(key, (byte) 0);
                Arrays.fill(boot, (byte) 0);
            }
            try {
                file.close();
            } catch (IOException ignored) {
                // Closing a disconnected storage provider may fail.
            }
        }
    }

    private static final class NestedSource implements ContainerHeader.Source {
        private final Session parent;
        private final VolumeFile file;
        private final Runnable release;
        private final byte[] page = new byte[16 * 1024];
        private long pageStart = -1;
        private int pageSize;
        private boolean released;

        NestedSource(Session parent, VolumeFile file, Runnable release) {
            this.parent = parent;
            this.file = file;
            this.release = release;
        }

        @Override public long size() { return file.size(); }

        @Override public synchronized void readFully(long offset, byte[] target) throws java.io.IOException {
            if (released || offset < 0 || offset > size() - target.length) throw new java.io.IOException("Invalid sector");
            for (int position = 0; position < target.length;) {
                if (pageStart < 0 || offset < pageStart || offset - pageStart >= pageSize) {
                    long start = offset - offset % page.length;
                    try {
                        pageSize = parent.readMedia(file, start, page, 0, page.length);
                    } catch (java.security.GeneralSecurityException failure) {
                        throw new java.io.IOException("Could not read nested volume", failure);
                    }
                    pageStart = start;
                    if (pageSize <= offset - pageStart) throw new java.io.IOException("Short sector");
                }
                int index = (int) (offset - pageStart);
                int count = Math.min(pageSize - index, target.length - position);
                System.arraycopy(page, index, target, position, count);
                offset += count;
                position += count;
            }
        }

        @Override public synchronized void close() {
            if (released) return;
            released = true;
            java.util.Arrays.fill(page, (byte) 0);
            try { file.close(); } finally { release.run(); }

        }
    }

    private static FatRoot.Listing listDirectory(byte[] boot, long size, FatRoot.Sectors sectors,
            FatRoot.Entry folder) throws IOException, GeneralSecurityException {
        if (ExFat.matches(boot)) return ExFat.list(boot, size, sectors, folder);
        return FatRoot.read(boot, size, sectors, folder == null ? 0 : folder.cluster());
    }

    private static byte[] read(Source file, long offset) throws IOException {
        byte[] bytes = new byte[512];
        file.readFully(offset, bytes);
        return bytes;
    }

    private static int crc(byte[] bytes, int start, int count) {
        CRC32 crc = new CRC32();
        crc.update(bytes, start, count);
        return (int) crc.getValue();
    }

    private static String filesystem(byte[] boot) {
        if (boot[510] != 0x55 || boot[511] != (byte) 0xaa) return null;
        String oem = new String(boot, 3, 8, java.nio.charset.StandardCharsets.US_ASCII);
        if (oem.equals("EXFAT   ")) return "exFAT";
        if (oem.equals("NTFS    ")) return "NTFS";
        for (int offset : new int[]{54, 82}) {
            String marker = new String(boot, offset, 8, java.nio.charset.StandardCharsets.US_ASCII).trim();
            if (marker.equals("FAT12") || marker.equals("FAT16") || marker.equals("FAT32")) return marker;
        }
        return null;
    }

    private ContainerHeader() {}
}





