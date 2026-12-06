package org.fileterritory.android;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class ZipExtraction {
    static final long FILE_LIMIT = 1L << 30;
    static final long TOTAL_LIMIT = 4 * FILE_LIMIT;
    static final int ENTRY_LIMIT = 20_000;
    record Item(int parent, String name, ZipEntry file) {}
    private record Path(int index, String exact, boolean directory) {}

    static ArrayList<Item> plan(ZipFile zip) throws IOException {
        return plan(zip, () -> false);
    }

    static ArrayList<Item> plan(ZipFile zip, BooleanSupplier cancelled) throws IOException {
        return plan(zip.stream().iterator(), cancelled);
    }

    static ArrayList<Item> plan(Iterator<? extends ZipEntry> source, BooleanSupplier cancelled) throws IOException {
        return plan(source, "", cancelled);
    }

    static ArrayList<Item> plan(Iterator<? extends ZipEntry> source, String scope, BooleanSupplier cancelled)
            throws IOException {
        if (!scope.isEmpty() && (!scope.endsWith("/") || !StreamArchive.validPath(scope))) {
            throw new IOException("Invalid archive folder");
        }
        int availableDepth = 64;
        for (int i = 0; i < scope.length(); i++) if (scope.charAt(i) == '/') availableDepth--;
        ArrayList<Item> result = new ArrayList<>();
        LinkedHashMap<String, Path> paths = new LinkedHashMap<>();
        java.util.HashSet<String> explicit = new java.util.HashSet<>();
        long total = 0;
        int count = 0;
        boolean found = scope.isEmpty(), explicitRoot = false;
        while (source.hasNext()) {
            checkCancelled(cancelled);
            if (++count > ENTRY_LIMIT) throw new IOException("ZIP scan limit");
            ZipEntry item = source.next();
            String name = item.getName();
            if (!name.startsWith(scope)) continue;
            if (name.length() > 4096) throw new IOException("ZIP name too long");
            found = true;
            if (!scope.isEmpty() && name.equals(scope)) {
                if (explicitRoot) throw new IOException("Duplicate archive folder");
                explicitRoot = true;
                continue;
            }
            name = name.substring(scope.length());
            String path = item.isDirectory() ? name.substring(0, name.length() - 1) : name;
            if (!explicit.add(path.toLowerCase(Locale.ROOT))) throw new IOException("Duplicate archive path");
            String[] parts = path.split("/", -1);
            if (parts.length > availableDepth) throw new IOException("ZIP depth limit");
            if (!item.isDirectory()) {
                long size = item.getSize();
                if (size < 0 || size > FILE_LIMIT || total + size > TOTAL_LIMIT) throw new IOException("ZIP output limit");
                total += size;
            }
            int parent = -1;
            StringBuilder prefix = new StringBuilder();
            for (int index = 0; index < parts.length; index++) {
                String part = parts[index];
                if (!ZipWriter.validName(part)) throw new IOException("Invalid archive path");
                if (index != 0) prefix.append('/');
                prefix.append(part);
                String exact = prefix.toString();
                String key = exact.toLowerCase(Locale.ROOT);
                boolean directory = index < parts.length - 1 || item.isDirectory();
                Path previous = paths.get(key);
                if (previous != null) {
                    if (!previous.exact().equals(exact) || !previous.directory() || !directory) {
                        throw new IOException("Conflicting archive paths");
                    }
                    parent = previous.index();
                    continue;
                }
                if (result.size() >= ENTRY_LIMIT) throw new IOException("Too many archive outputs");
                int next = result.size();
                result.add(new Item(parent, part, directory ? null : item));
                paths.put(key, new Path(next, exact, directory));
                parent = next;
            }
        }
        if (!found) throw new IOException("Archive folder no longer exists");
        return result;
    }

    static void write(ZipFile zip, ZipEntry item, OutputStream destination) throws IOException {
        write(zip, item, destination, () -> false);
    }

    static void verify(ZipFile zip, BooleanSupplier cancelled, IntConsumer verified) throws IOException {
        int checked = 0;
        for (Item item : plan(zip, cancelled)) {
            checkCancelled(cancelled);
            if (item.file() == null) continue;
            write(zip, item.file(), OutputStream.nullOutputStream(), cancelled);
            verified.accept(++checked);
        }
    }

    static String sha256(ZipFile zip, ZipEntry entry, BooleanSupplier cancelled)
            throws IOException, java.security.GeneralSecurityException {
        if (entry.getSize() < 0 || entry.getSize() > FILE_LIMIT) throw new IOException("ZIP entry size limit");
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        try (var output = new java.security.DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
            write(zip, entry, output, cancelled);
        }
        return String.format(Locale.ROOT, "%064x", new java.math.BigInteger(1, digest.digest()));
    }

    static void write(ZipFile zip, ZipEntry item, OutputStream destination, BooleanSupplier cancelled) throws IOException {
        checkCancelled(cancelled);
        try (InputStream input = zip.getInputStream(item)) {
            CRC32 crc = new CRC32();
            byte[] buffer = new byte[65536];
            long written = 0;
            try {
                int count;
                while ((count = input.read(buffer)) != -1) {
                    written += count;
                    checkCancelled(cancelled);
                    if (written > item.getSize()) throw new IOException("Unexpected entry size");
                    crc.update(buffer, 0, count);
                    destination.write(buffer, 0, count);
                }
                if (written != item.getSize() || crc.getValue() != item.getCrc()) {
                    throw new IOException("Unexpected entry checksum");
                }
            } finally {
                Arrays.fill(buffer, (byte) 0);
            }
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
    }

    private ZipExtraction() {}
}
