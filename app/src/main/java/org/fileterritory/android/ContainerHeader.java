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

    interface WritableSource extends Source {
        void writeFully(long offset, byte[] bytes) throws IOException;
        void sync() throws IOException;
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
                    Arrays.copyOfRange(header, 256, 256 + chosen.keyBytes()), boot.clone(), chosen, ntfs,
                    "FAT32".equals(root.type()) && (boot[40] & 0x8f) <= 0x80);
            if (session != null) session.rememberDirectories(null, root);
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
        static final int MAX_IMPORT_BYTES = 4 * 1024 * 1024;
        private final Source file;
        private final long start;
        private final long size;
        private final byte[] key;
        private final byte[] boot;
        private final ContainerCipher algorithm;
        private final Ntfs ntfs;
        private final boolean writableFat32, writableExFat, editableExFat;
        private record DirectoryParent(FatRoot.Entry entry, FatRoot.Entry parent) {}
        private final java.util.LinkedHashMap<Long, DirectoryParent> directoryParents =
                new java.util.LinkedHashMap<>(16, 0.75f, true) {
                    @Override protected boolean removeEldestEntry(java.util.Map.Entry<Long, DirectoryParent> eldest) {
                        return size() > 16_384;
                    }
                };
        private final java.util.HashMap<Long, FatRoot.Entry> changedDirectories = new java.util.HashMap<>();
        private boolean closed;
        private boolean writeFailed;

        private Session(Source file, long start, long size, byte[] key, byte[] boot, ContainerCipher algorithm,
                Ntfs ntfs, boolean writableFat32) {
            this.file = file;
            this.start = start;
            this.size = size;
            this.key = key;
            this.boot = boot;
            this.algorithm = algorithm;
            this.ntfs = ntfs;
            this.writableFat32 = writableFat32 && file instanceof WritableSource;
            this.writableExFat = file instanceof WritableSource && ExFat.matches(boot) && (boot[106] & 0x06) == 0;
            this.editableExFat = writableExFat && boot[110] == 1;
        }

        FatRoot.Listing list(FatRoot.Entry folder) throws IOException, GeneralSecurityException {
            if (!editableExFat) return readListing(folder);
            synchronized (this) {
                FatRoot.Entry current = currentFolder(folder);
                FatRoot.Listing listing = readListing(current);
                rememberDirectories(current, listing);
                return listing;
            }
        }

        private FatRoot.Listing readListing(FatRoot.Entry folder) throws IOException, GeneralSecurityException {
            return withSectors((boot, sectors) -> ntfs == null ? listDirectory(boot, size / 512, sectors, folder)
                    : ntfs.list(folder, sectors));
        }

        private void rememberDirectories(FatRoot.Entry parent, FatRoot.Listing listing) {
            if (!editableExFat || listing == null) return;
            for (FatRoot.Entry entry : listing.entries()) {
                if (entry.directory()) directoryParents.put(entry.cluster(), new DirectoryParent(entry, parent));
            }
        }

        private FatRoot.Entry currentFolder(FatRoot.Entry folder) {
            if (folder == null || !editableExFat) return folder;
            return changedDirectories.getOrDefault(folder.cluster(), folder);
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

        synchronized boolean canReplace(FatRoot.Entry entry) {
            return writableText() && !entry.directory() && !entry.readOnly() && entry.size() <= 512 * 1024
                    && (editableExFat || entry.size() == entry.initialized())
                    && (writable() || entry.size() > 0);
        }

        synchronized boolean writable() { return !closed && !writeFailed && (writableFat32 || editableExFat); }

        synchronized boolean writableText() { return !closed && !writeFailed && (writableFat32 || writableExFat); }
        synchronized boolean canResize() { return writable(); }
        synchronized long revision() { return revision; }

        private long revision;
        private record SectorChange(long offset, byte[] original, byte[] replacement) {}

        synchronized boolean replaceSameSize(FatRoot.Entry folder, FatRoot.Entry entry, byte[] content, byte[] expected)
                throws IOException, GeneralSecurityException {
            if (!canReplace(entry) || content.length != entry.size() || entry.size() != entry.initialized()
                    || (folder != null && folder.readOnly())) {
                throw new IOException("Cannot replace container entry");
            }
            FatRoot.Listing listing = list(folder);
            if (listing == null || !listing.entries().contains(entry)) throw new IOException("Entry changed");
            var writable = (WritableSource) file;
            var decrypt = algorithm.decryptor(key, 0);
            var encrypt = algorithm.encryptor(key);
            var checksum = java.security.MessageDigest.getInstance("SHA-256");
            var changes = new java.util.ArrayList<SectorChange>();
            FatRoot.Sectors sectors = sector -> {
                long offset = sectorOffset(sector);
                byte[] data = read(file, offset);
                decrypt.decrypt(data, 0, offset / 512);
                return data;
            };
            try (var indexed = FatRoot.openRandomFile(boot, size / 512, entry)) {
                indexed.validateChainEnd(sectors);
                int position = 0;
                while (position < content.length) {
                    long offset = sectorOffset(indexed.sectorAt(position, sectors));
                    byte[] original = read(file, offset);
                    byte[] page = original.clone();
                    try {
                        decrypt.decrypt(page, 0, offset / 512);
                        int count = Math.min(page.length, content.length - position);
                        checksum.update(page, 0, count);
                        System.arraycopy(content, position, page, 0, count);
                        encrypt.encryptSector(page, offset / 512);
                        changes.add(new SectorChange(offset, original, page));
                        position += count;
                    } catch (GeneralSecurityException | RuntimeException failure) {
                        Arrays.fill(page, (byte) 0);
                        throw failure;
                    }
                }
                if (!java.security.MessageDigest.isEqual(expected, checksum.digest())) return false;
                commit(writable, changes);
                return true;
            } finally {
                for (var change : changes) {
                    Arrays.fill(change.original(), (byte) 0);
                    Arrays.fill(change.replacement(), (byte) 0);
                }
            }
        }

        synchronized void editDirectory(FatRoot.Entry folder, FatRoot.Entry entry, String name, boolean directory)
                throws IOException, GeneralSecurityException {
            if (entry != null && entry.readOnly()) throw new IOException("Container item is read-only");
            if (editableExFat) updateExFat(folder, entry, name, directory, null);
            else updateFat32(folder, edit -> { edit.apply(folder, entry, name, directory, null); return null; });
        }

        synchronized void importFile(FatRoot.Entry folder, String name, byte[] content)
                throws IOException, GeneralSecurityException {
            if (content.length > MAX_IMPORT_BYTES) throw new IOException("Container import exceeds memory limit");
            if (editableExFat) updateExFat(folder, null, name, false, content);
            else updateFat32(folder, edit -> { edit.apply(folder, null, name, false, content); return null; });
        }

        synchronized void duplicateFile(FatRoot.Entry folder, FatRoot.Entry entry)
                throws IOException, GeneralSecurityException {
            if (!writable() || entry.directory() || entry.size() > MAX_IMPORT_BYTES) {
                throw new IOException("Container file cannot be duplicated");
            }
            var listing = list(folder);
            if (!listing.entries().contains(entry)) throw new IOException("Container file changed");
            byte[] content = readFile(entry, MAX_IMPORT_BYTES);
            try {
                if (editableExFat) updateExFat(folder, null, entry.name(), false, content, true);
                else {
                    String name = DuplicateNames.choose(entry.name(), false, 255,
                            candidate -> listing.entries().stream().anyMatch(item -> candidate.equalsIgnoreCase(item.name())));
                    importFile(folder, name, content);
                }
            } finally { Arrays.fill(content, (byte) 0); }
        }

        synchronized FatRoot.Entry resize(FatRoot.Entry folder, FatRoot.Entry entry, byte[] content, byte[] expected)
                throws IOException, GeneralSecurityException {
            if (!canResize() || !canReplace(entry) || content.length > 512 * 1024) {
                throw new IOException("Resize not supported");
            }
            if (!list(folder).entries().contains(entry)) return null;
            byte[] previous = readFile(entry, 512 * 1024);
            try {
                var digest = java.security.MessageDigest.getInstance("SHA-256");
                if (!java.security.MessageDigest.isEqual(expected, digest.digest(previous))) return null;
            } finally { Arrays.fill(previous, (byte) 0); }
            return editableExFat ? updateExFat(folder, entry, entry.name(), false, content)
                    : updateFat32(folder, edit -> edit.resize(folder, entry, content));
        }

        private interface Fat32Edit<T> {
            T apply(Fat32DirectoryEdit directory) throws IOException, GeneralSecurityException;
        }

        private interface Edit<T> {
            T apply(FatRoot.Sectors read, SectorWriter write) throws IOException, GeneralSecurityException;
        }

        private interface SectorWriter {
            void write(java.util.Map<Long, byte[]> pages) throws IOException, GeneralSecurityException;
        }

        private <T> T updateFat32(FatRoot.Entry folder, Fat32Edit<T> operation)
                throws IOException, GeneralSecurityException {
            return updateDirectory(folder, (read, write) -> {
                var geometry = FatRoot.geometry(boot, size / 512);
                if (geometry == null || !geometry.fat32()) throw new IOException("Cannot edit filesystem");
                try (var edit = new Fat32DirectoryEdit(boot, geometry, read)) {
                    T result = operation.apply(edit);
                    write.write(edit.changes());
                    return result;
                }
            });
        }

        private FatRoot.Entry updateExFat(FatRoot.Entry folder, FatRoot.Entry entry, String name,
                boolean directory, byte[] content) throws IOException, GeneralSecurityException {
            return updateExFat(folder, entry, name, directory, content, false);
        }

        private FatRoot.Entry updateExFat(FatRoot.Entry folder, FatRoot.Entry entry, String name,
                boolean directory, byte[] content, boolean duplicate) throws IOException, GeneralSecurityException {
            FatRoot.Entry current = currentFolder(folder);
            FatRoot.Entry target = entry != null && entry.directory() ? currentFolder(entry) : entry;
            DirectoryParent location = current == null ? null : directoryParents.get(current.cluster());
            boolean known = location != null && location.entry().equals(current);
            FatRoot.Entry parent = known ? currentFolder(location.parent()) : null;
            ExFatDirectoryEdit.EditResult result = updateDirectory(current, (read, write) -> {
                try (var edit = new ExFatDirectoryEdit(boot, ExFat.geometry(boot, size / 512), read)) {
                    String destination = duplicate ? edit.duplicateName(current, name) : name;
                    var updated = edit.apply(current, parent, known, target, destination, directory, content);
                    write.write(edit.changes());
                    return updated;
                }
            });
            if (current != null && !current.equals(result.folder())) {
                changedDirectories.put(current.cluster(), result.folder());
                directoryParents.put(current.cluster(), new DirectoryParent(result.folder(), parent));
            }
            if (target != null && target.directory()) {
                directoryParents.remove(target.cluster());
                if (result.entry() == null) changedDirectories.remove(target.cluster());
                else changedDirectories.put(target.cluster(), result.entry());
            }
            if (result.entry() != null && result.entry().directory()) {
                directoryParents.put(result.entry().cluster(), new DirectoryParent(result.entry(), result.folder()));
            }
            return result.entry();
        }

        private <T> T updateDirectory(FatRoot.Entry folder, Edit<T> operation)
                throws IOException, GeneralSecurityException {
            if (!writable() || (folder != null && folder.readOnly())) {
                throw new IOException("Container or item is read-only");
            }
            var decrypt = algorithm.decryptor(key, 0);
            var encrypt = algorithm.encryptor(key);
            var originalPages = new java.util.HashMap<Long, byte[]>();
            var changes = new java.util.ArrayList<SectorChange>();
            try {
                FatRoot.Sectors readPage = sector -> {
                    long offset = sectorOffset(sector);
                    byte[] original = originalPages.get(sector);
                    if (original == null) {
                        original = read(file, offset);
                        originalPages.put(sector, original);
                    }
                    byte[] page = original.clone();
                    decrypt.decrypt(page, 0, offset / 512);
                    return page;
                };
                T result = operation.apply(readPage, pages -> {
                    for (var item : pages.entrySet()) {
                        long offset = sectorOffset(item.getKey());
                        byte[] encrypted = item.getValue().clone();
                        encrypt.encryptSector(encrypted, offset / 512);
                        byte[] original = originalPages.get(item.getKey());
                        if (!Arrays.equals(original, encrypted)) changes.add(new SectorChange(offset, original, encrypted));
                    }
                    commit((WritableSource) file, changes);
                });
                revision++;
                return result;
            } finally {
                for (byte[] original : originalPages.values()) Arrays.fill(original, (byte) 0);
                for (var change : changes) Arrays.fill(change.replacement(), (byte) 0);
            }
        }

        private void commit(WritableSource writable, java.util.List<SectorChange> changes) throws IOException {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
            int attempted = 0;
            try {
                for (var change : changes) {
                    if (!Arrays.equals(change.original(), read(file, change.offset()))) {
                        throw new IOException("Container changed during save");
                    }
                    attempted++;
                    writable.writeFully(change.offset(), change.replacement());
                }
                writable.sync();
                for (var change : changes) {
                    if (!Arrays.equals(change.replacement(), read(file, change.offset()))) {
                        throw new IOException("Container write verification failed");
                    }
                }
            } catch (IOException failure) {
                try {
                    for (int i = attempted - 1; i >= 0; i--) {
                        var change = changes.get(i);
                        writable.writeFully(change.offset(), change.original());
                    }
                    if (attempted != 0) writable.sync();
                } catch (IOException rollback) {
                    writeFailed = true;
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        }

        private long sectorOffset(long sector) throws IOException {
            if (sector < 0 || sector >= size / 512) throw new IOException("Sector outside volume");
            return start + sector * 512;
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
                directoryParents.clear();
                changedDirectories.clear();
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





