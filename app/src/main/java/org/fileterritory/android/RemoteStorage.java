package org.fileterritory.android;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

interface RemoteStorage extends AutoCloseable {
    int LIST_LIMIT = 20_000;
    int TIMEOUT_MILLIS = 15_000;
    record Entry(String name, boolean directory, long size, long modified) {}

    List<Entry> list(String relative) throws IOException;
    InputStream open(String relative) throws IOException;
    void mkdir(String relative) throws IOException;
    void rename(String source, String destination) throws IOException;
    void delete(String relative, boolean directory) throws IOException;
    OutputStream create(String relative) throws IOException;
    @Override void close();

    default void downloadTo(String relative, OutputStream output, long limit) throws IOException {
        try (var input = open(relative)) {
            byte[] buffer = new byte[65536];
            long size = 0;
            for (int count; (count = input.read(buffer)) != -1;) {
                checkCancelled(() -> false);
                if (count > limit - size) throw new IOException("Remote file exceeds buffer limit");
                output.write(buffer, 0, count);
                size += count;
            }
        }
    }

    static boolean validName(String name) {
        return name != null && name.length() <= 255 && ZipWriter.validName(name)
                && name.chars().noneMatch(ch -> "?*<>|\"".indexOf(ch) >= 0);
    }

    static void checkPath(String relative) throws IOException {
        if (relative.length() > 4096) throw new IOException("Remote path limit");
        if (relative.isEmpty()) return;
        for (String part : relative.split("/", -1)) {
            if (!validName(part)) throw new IOException("Invalid remote path");
        }
    }

    static String child(String folder, String name) { return folder.isEmpty() ? name : folder + "/" + name; }

    static void checkMember(String relative) throws IOException {
        checkPath(relative);
        if (relative.isEmpty()) throw new IOException("A member path is required");
    }

    default void upload(String folder, String name, InputStream input, BooleanSupplier cancelled,
            LongConsumer progress) throws IOException {
        if (!validName(name)) throw new IOException("Invalid remote name");
        if (input == null) throw new IOException("Unavailable upload source");
        String staging = child(folder, ".fileterritory-" + UUID.randomUUID());
        String temporary = child(staging, "upload");
        mkdir(staging);
        boolean published = false;
        Throwable problem = null;
        try {
            try (OutputStream output = create(temporary)) {
                long bytes = 0;
                byte[] buffer = new byte[64 * 1024];
                while (true) {
                    checkCancelled(cancelled);
                    int count = input.read(buffer);
                    if (count < 0) break;
                    output.write(buffer, 0, count);
                    progress.accept(bytes += count);
                }
            }
            checkCancelled(cancelled);
            rename(temporary, child(folder, name));
            published = true;
        } catch (IOException | RuntimeException failure) {
            problem = failure;
            throw failure;
        } finally {
            try {
                if (!published) {
                    for (Entry entry : list(staging)) {
                        if (entry.name().equals("upload") && !entry.directory()) delete(temporary, false);
                    }
                }
                delete(staging, true);
            } catch (IOException | RuntimeException cleanup) {
                if (problem != null) problem.addSuppressed(cleanup);
                else throw new IOException("Upload saved but staging could not be removed", cleanup);
            }
        }
    }

    static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
    }

    default void deleteTree(String path, boolean directory) throws IOException {
        var plan = new java.util.ArrayList<java.util.Map.Entry<String, Boolean>>();
        plan.add(java.util.Map.entry(path, directory));
        for (int i = 0; i < plan.size(); i++) {
            checkCancelled(() -> false);
            var current = plan.get(i);
            checkMember(current.getKey());
            if (!current.getValue()) continue;
            List<Entry> children = list(current.getKey());
            if (children.size() > LIST_LIMIT - plan.size()) throw new IOException("Remote deletion limit");
            for (Entry child : children) plan.add(java.util.Map.entry(child(current.getKey(), child.name()), child.directory()));
        }
        for (int i = plan.size() - 1; i >= 0; i--) {
            checkCancelled(() -> false);
            var item = plan.get(i);
            delete(item.getKey(), item.getValue());
        }
    }
}
