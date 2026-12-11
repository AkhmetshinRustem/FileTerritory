package org.fileterritory.android;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.Consumer;

final class DiskAnalysis {
    static final int MAX_ENTRIES = 250_000;
    private static final int MAX_DEPTH = 128;
    private static final Comparator<Node> BY_SIZE =
            Comparator.comparingLong((Node node) -> node.bytes).reversed().thenComparing(node -> node.name);

    static final class Node {
        final Node parent;
        final String name;
        final boolean directory;
        final List<Node> children;
        final Object key;
        long bytes;
        long files;
        long folders;
        int skipped;

        private Node(Node parent, String name, boolean directory, Object key) {
            this.parent = parent;
            this.name = name;
            this.directory = directory;
            this.key = key;
            children = directory ? new ArrayList<>() : List.of();
        }

        String relativePath() {
            var parts = new ArrayDeque<String>();
            for (Node item = this; item.parent != null; item = item.parent) parts.addFirst(item.name);
            return String.join("/", parts);
        }
    }

    record Progress(int entries, long bytes, String folder) {}
    record Result(Node root, boolean limited, boolean readable) {}
    record Item(Object key, String name, boolean directory, long bytes) {}
    interface Source {
        boolean read(Object folder, java.util.function.Predicate<Item> accept) throws IOException;
        default Object directoryIdentity(Object key) { return key; }
    }

    static Result scan(Object folder, String name, Source source, int budget, Runnable check, Consumer<Progress> progress) {
        var scanner = new Scan(budget, check, progress);
        var root = new Node(null, name, true, folder);
        scanner.directories.add(source.directoryIdentity(folder));
        boolean readable = scanner.folder(source, root, 0);
        check.run();
        return new Result(root, scanner.limited, readable);
    }

    static Source local(Path root) {
        return (folder, accept) -> {
            Path path = root.resolve((String) folder).normalize();
            if (!path.startsWith(root) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Folder unavailable");
            }
            boolean complete = true;
            try (var children = Files.newDirectoryStream(path)) {
                for (Path child : children) {
                    try {
                        var metadata = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (!metadata.isDirectory() && !metadata.isRegularFile()) continue;
                        boolean directory = metadata.isDirectory();
                        Object key = directory ? root.relativize(child).toString() : null;
                        if (!accept.test(new Item(key, child.getFileName().toString(), directory, metadata.size()))) break;
                    } catch (IOException | SecurityException failure) {
                        complete = false;
                    }
                }
            }
            return complete;
        };
    }

    static void deleteLocal(Path storage, String relative, boolean directory, Runnable check) throws IOException {
        Path root = storage.toRealPath();
        Path target = root.resolve(relative).normalize();
        if (target.equals(root) || !target.startsWith(root) || !target.equals(target.toRealPath())) {
            throw new IOException("Invalid deletion target");
        }
        var attributes = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (directory ? !attributes.isDirectory() : !attributes.isRegularFile()) {
            throw new IOException("The item type changed");
        }
        check.run();
        if (!directory) {
            Files.delete(target);
            return;
        }
        Files.walkFileTree(target, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) {
                check.run();
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                check.run();
                Files.delete(path);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path path, IOException failure) throws IOException {
                if (failure != null) throw failure;
                check.run();
                Files.delete(path);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static final class Scan {
        final int budget;
        final Runnable check;
        final Consumer<Progress> progress;
        final HashSet<Object> directories = new HashSet<>();
        int entries;
        long bytes;
        long nextUpdate;
        boolean limited;

        Scan(int budget, Runnable check, Consumer<Progress> progress) {
            this.budget = budget;
            this.check = check;
            this.progress = progress;
        }

        boolean folder(Source source, Node parent, int depth) {
            check.run();
            if (depth == MAX_DEPTH) {
                parent.skipped++;
                limited = true;
                return false;
            }
            boolean opened;
            try {
                boolean complete = source.read(parent.key, item -> {
                    check.run();
                    if (entries == budget) {
                        limited = true;
                        parent.skipped++;
                        return false;
                    }
                    entries++;
                    long now = System.nanoTime();
                    if (now >= nextUpdate) {
                        nextUpdate = now + 160_000_000;
                        progress.accept(new Progress(entries, bytes, parent.name));
                    }
                    add(source, item, parent, depth);
                    return !limited || entries < budget;
                });
                opened = true;
                if (!complete) parent.skipped++;
            } catch (IOException | DirectoryIteratorException | SecurityException failure) {
                parent.skipped++;
                opened = parent.files > 0 || parent.folders > 0;
            }
            parent.children.sort(BY_SIZE);
            return opened;
        }

        void add(Source source, Item item, Node parent, int depth) {
            var node = new Node(parent, item.name(), item.directory(), item.key());
            if (node.directory) {
                if (!directories.add(source.directoryIdentity(node.key))) {
                    parent.skipped++;
                    return;
                }
                folder(source, node, depth + 1);
                parent.folders += node.folders + 1;
                parent.skipped += node.skipped;
            } else {
                node.files = 1;
                node.bytes = Math.max(0, item.bytes());
                if (item.bytes() < 0) parent.skipped++;
                bytes = sum(bytes, node.bytes);
            }
            parent.files += node.files;
            parent.bytes = sum(parent.bytes, node.bytes);
            parent.children.add(node);
        }
    }

    static List<Node> largest(Node folder, int limit, Runnable check) {
        return largest(folder, limit, item -> true, check);
    }

    static List<Node> largest(Node folder, int limit, java.util.function.Predicate<Node> accepts, Runnable check) {
        var best = new PriorityQueue<Node>(limit, BY_SIZE.reversed());
        var pending = new ArrayDeque<Node>();
        pending.push(folder);
        while (!pending.isEmpty()) {
            check.run();
            for (Node child : pending.pop().children) {
                if (child.directory) {
                    if (child.files > 0) pending.push(child);
                } else if (accepts.test(child) && (best.size() < limit || BY_SIZE.compare(child, best.element()) < 0)) {
                    if (best.size() == limit) best.remove();
                    best.add(child);
                }
            }
        }
        return best.stream().sorted(BY_SIZE).toList();
    }

    interface FileHash { String read(Node file, Runnable check) throws IOException; }
    interface FileDelete { void delete(Node file) throws IOException; }

    static int deleteCopies(Node keep, List<Node> copies, FileHash hash, FileDelete delete, Runnable check) {
        int removed = 0;
        try {
            var expected = hash.read(keep, check);
            for (var file : copies) {
                check.run();
                if (file == keep || file.directory || file.bytes != keep.bytes) continue;
                try {
                    if (expected.equals(hash.read(file, check)) && expected.equals(hash.read(keep, check))) {
                        delete.delete(file);
                        removed++;
                    }
                } catch (IOException | SecurityException unavailable) { /* Keep files that could not be verified. */ }
            }
        } catch (IOException | SecurityException | java.util.concurrent.CancellationException stopped) {
            // The caller can report the number of completed deletions.
        }
        return removed;
    }
    record Duplicates(List<List<Node>> groups, boolean partial) {}

    static List<Node> files(Node folder, Runnable check) {
        var result = new ArrayList<Node>();
        var pending = new ArrayDeque<Node>();
        pending.push(folder);
        while (!pending.isEmpty()) {
            check.run();
            for (Node child : pending.pop().children) {
                if (child.directory) pending.push(child);
                else result.add(child);
            }
        }
        return result;
    }

    static Duplicates duplicates(Node folder, long budget, FileHash hash, Runnable check) {
        var sizes = new java.util.TreeMap<Long, List<Node>>();
        for (var file : files(folder, check)) {
            if (file.bytes > 0) sizes.computeIfAbsent(file.bytes, ignored -> new ArrayList<>()).add(file);
        }
        var groups = new ArrayList<List<Node>>();
        boolean partial = false;
        for (var size : sizes.entrySet()) {
            if (size.getValue().size() < 2) continue;
            var byHash = new java.util.LinkedHashMap<String, List<Node>>();
            for (Node file : size.getValue()) {
                check.run();
                if (file.bytes > budget) { partial = true; break; }
                budget -= file.bytes;
                try { byHash.computeIfAbsent(hash.read(file, check), ignored -> new ArrayList<>()).add(file); }
                catch (IOException | SecurityException unavailable) { partial = true; }
            }
            for (var group : byHash.values()) if (group.size() > 1) groups.add(group);
        }
        groups.sort(Comparator.comparingLong((List<Node> group) -> group.get(0).bytes).reversed());
        return new Duplicates(groups, partial);
    }

    static String digest(java.io.InputStream input, long expected, Runnable check) throws IOException {
        if (input == null) throw new IOException("File unavailable");
        try (input) {
            var sha = java.security.MessageDigest.getInstance("SHA-256");
            var bytes = new byte[64 * 1024];
            long remaining = expected;
            while (remaining > 0) {
                check.run();
                int count = input.read(bytes, 0, (int) Math.min(bytes.length, remaining));
                if (count < 1) throw new IOException("File size changed");
                sha.update(bytes, 0, count);
                remaining -= count;
            }
            if (input.read() != -1) throw new IOException("File size changed");
            return java.util.HexFormat.of().formatHex(sha.digest());
        } catch (java.security.NoSuchAlgorithmException missing) { throw new IOException(missing); }
    }

    private static long sum(long first, long second) {
        return first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second;
    }

    private DiskAnalysis() {}
}
