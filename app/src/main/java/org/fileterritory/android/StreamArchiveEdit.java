package org.fileterritory.android;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;

final class StreamArchiveEdit {
    interface Scan { int run(StreamArchive.Visitor visitor) throws IOException; }

    record Request(ZipEdit.Change change, String folder, List<ZipEdit.Addition> additions) {}
    record Plan(Map<String, StreamArchive.Entry> originals, Map<String, StreamArchive.Entry> targets,
            Map<StreamArchive.Entry, ZipWriter.Source> additions) {}

    static Plan plan(Scan scan, Request request, BooleanSupplier cancelled) throws IOException {
        var originals = new HashMap<String, StreamArchive.Entry>();
        var targets = new HashMap<String, StreamArchive.Entry>();
        var additions = new LinkedHashMap<StreamArchive.Entry, ZipWriter.Source>();
        ZipEdit.Change change = request.change();
        String parent = change == null ? request.folder() : change.member().substring(0, change.member().lastIndexOf('/') + 1);
        String newRoot = change == null || change.newName() == null ? null : parent + change.newName();
        if (newRoot != null && !ZipWriter.validName(change.newName())) throw new IOException("Invalid archive name");
        boolean[] found = {change == null && parent.isEmpty()};
        int skipped = scan.run((entry, input) -> {
            RemoteStorage.checkCancelled(cancelled);
            String name = entry.name();
            if (originals.putIfAbsent(name, entry) != null) throw new IOException("Repeated archive member");
            boolean match = change != null && (change.directory() ? name.startsWith(change.member() + "/")
                    : name.equals(change.member()) && !entry.directory());
            if (match) {
                found[0] = true;
                if (newRoot == null) return;
                name = newRoot + name.substring(change.member().length());
            } else if (newRoot != null && isWithin(name, newRoot)) {
                throw new IOException("Archive destination already exists");
            }
            if (change == null && name.startsWith(parent)) found[0] = true;
            targets.put(entry.name(), new StreamArchive.Entry(name, entry.size(), entry.modified(), entry.directory()));
        });
        if (skipped != 0 || !found[0]) throw new IOException("Archive has unsupported or missing members");
        if (change != null && newRoot == null && !parent.isEmpty()
                && targets.values().stream().noneMatch(entry -> entry.name().startsWith(parent))) {
            additions.put(new StreamArchive.Entry(parent, 0, -1, true), null);
        }
        for (var addition : request.additions()) {
            if (!ZipWriter.validName(addition.name()) || addition.size() < 0) throw new IOException("Missing addition size or invalid name");
            String root = parent + addition.name();
            if (targets.values().stream().anyMatch(entry -> isWithin(entry.name(), root))) {
                throw new IOException("Archive addition already exists");
            }
            boolean directory = addition.source() == null;
            var entry = new StreamArchive.Entry(root + (directory ? "/" : ""), addition.size(), -1, directory);
            if (additions.containsKey(entry)) throw new IOException("Repeated archive addition");
            additions.put(entry, addition.source());
        }
        validate(originals.values().stream().toList(), List.of(), cancelled);
        validate(targets.values().stream().toList(), additions.keySet().stream().toList(), cancelled);
        return new Plan(originals, targets, additions);
    }

    private static boolean isWithin(String name, String root) {
        String key = name.toLowerCase(Locale.ROOT);
        String prefix = root.toLowerCase(Locale.ROOT);
        return key.equals(prefix) || key.startsWith(prefix + "/");
    }

    private static void validate(List<StreamArchive.Entry> current, List<StreamArchive.Entry> additions,
            BooleanSupplier cancelled) throws IOException {
        var entries = new java.util.ArrayList<ZipEntry>(current.size() + additions.size());
        for (var group : List.of(current, additions)) for (var item : group) {
            if (!StreamArchive.validPath(item.name()) || item.size() < 0) throw new IOException("Unsafe archive path");
            var entry = new ZipEntry(item.name());
            entry.setSize(item.size());
            entries.add(entry);
        }
        ZipExtraction.plan(entries.iterator(), cancelled);
    }

    static void copy(Scan scan, Plan plan, StreamArchive.Visitor output, BooleanSupplier cancelled) throws IOException {
        var remaining = new HashMap<>(plan.originals());
        int skipped = scan.run((entry, input) -> {
            RemoteStorage.checkCancelled(cancelled);
            if (!entry.equals(remaining.remove(entry.name()))) throw new IOException("Source archive changed during editing");
            StreamArchive.Entry target = plan.targets().get(entry.name());
            if (target != null) output.visit(target, input);
        });
        if (skipped != 0 || !remaining.isEmpty()) throw new IOException("Source archive changed during editing");
        for (var item : plan.additions().entrySet()) {
            RemoteStorage.checkCancelled(cancelled);
            try (var input = item.getValue() == null ? InputStream.nullInputStream() : item.getValue().open()) {
                if (input == null) throw new IOException("Missing addition stream");
                output.visit(item.getKey(), input);
            }
        }
        RemoteStorage.checkCancelled(cancelled);
    }

    static void writeTar(OutputStream destination, boolean gzip, Scan scan, Plan plan,
            BooleanSupplier cancelled) throws IOException {
        try (var output = new TarArchiveOutputStream(gzip ? new GZIPOutputStream(destination) : destination, "UTF-8")) {
            output.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            output.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            output.setAddPaxHeadersForNonAsciiNames(true);
            byte[] buffer = new byte[64 * 1024];
            copy(scan, plan, (entry, input) -> {
                var item = new TarArchiveEntry(entry.name());
                item.setSize(entry.size());
                if (entry.modified() >= 0) item.setLastModifiedTime(FileTime.fromMillis(entry.modified()));
                output.putArchiveEntry(item);
                if (!entry.directory()) transfer(entry, input, output::write, buffer, cancelled);
                output.closeArchiveEntry();
            }, cancelled);
        }
    }

    static void writeSevenZ(SeekableByteChannel destination, Scan scan, Plan plan,
            BooleanSupplier cancelled) throws IOException {
        try (var output = new SevenZOutputFile(destination)) {
            byte[] buffer = new byte[64 * 1024];
            copy(scan, plan, (entry, input) -> {
                var item = new SevenZArchiveEntry();
                item.setName(entry.directory() ? entry.name().substring(0, entry.name().length() - 1) : entry.name());
                item.setDirectory(entry.directory());
                if (entry.modified() >= 0) item.setLastModifiedTime(FileTime.fromMillis(entry.modified()));
                output.putArchiveEntry(item);
                if (!entry.directory()) transfer(entry, input, output::write, buffer, cancelled);
                output.closeArchiveEntry();
            }, cancelled);
        }
    }

    private interface Write { void write(byte[] bytes, int offset, int count) throws IOException; }

    private static void transfer(StreamArchive.Entry entry, InputStream input, Write output, byte[] buffer,
            BooleanSupplier cancelled) throws IOException {
        long remaining = entry.size();
        while (remaining > 0) {
            RemoteStorage.checkCancelled(cancelled);
            int count = input.read(buffer, 0, (int) Math.min(remaining, buffer.length));
            if (count <= 0) throw new IOException("Truncated archive member");
            output.write(buffer, 0, count);
            remaining -= count;
        }
        if (input.read() != -1) throw new IOException("Archive member changed size");
    }

    private StreamArchiveEdit() {}
}
