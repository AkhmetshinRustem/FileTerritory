package org.fileterritory.android;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class ZipEdit {
    record Change(String member, boolean directory, String newName) {}
    record Addition(String name, long size, ZipWriter.Source source) {}
    record Member(ZipEntry original, ZipEntry target, Addition addition) {
        Member(ZipEntry original, ZipEntry target) { this(original, target, null); }
    }

    static List<Member> plan(ZipFile source, Change change, BooleanSupplier cancelled) throws IOException {
        ZipExtraction.plan(source, cancelled);
        if (change.newName() != null && !ZipWriter.validName(change.newName())) {
            throw new IOException("Invalid ZIP member name");
        }
        String member = change.member();
        String prefix = change.directory() ? member + "/" : member;
        String parent = member.substring(0, member.lastIndexOf('/') + 1);
        String renamedKey = change.newName() == null ? null : (parent + change.newName()).toLowerCase(Locale.ROOT);
        var members = new ArrayList<Member>();
        var outputEntries = new ArrayList<ZipEntry>();
        boolean found = false;
        var entries = source.entries();
        while (entries.hasMoreElements()) {
            checkCancelled(cancelled);
            ZipEntry original = entries.nextElement();
            String name = original.getName();
            boolean match = change.directory() ? name.startsWith(prefix) : name.equals(member);
            if (match) {
                found = true;
                if (change.newName() == null) continue;
                name = parent + change.newName() + name.substring(member.length());
            } else if (renamedKey != null) {
                String key = name.toLowerCase(Locale.ROOT);
                if (key.equals(renamedKey) || key.startsWith(renamedKey + "/")) {
                    throw new IOException("ZIP destination already exists");
                }
            }
            ZipEntry target = copyMetadata(original, name);
            outputEntries.add(target);
            members.add(new Member(original, target));
        }
        if (!found) throw new IOException("ZIP member no longer exists");
        if (change.newName() == null && !parent.isEmpty()
                && outputEntries.stream().noneMatch(entry -> entry.getName().startsWith(parent))) {
            ZipEntry directory = new ZipEntry(parent);
            directory.setSize(0);
            outputEntries.add(directory);
            members.add(new Member(null, directory));
        }
        ZipExtraction.plan(outputEntries.iterator(), cancelled);
        return members;
    }

    static List<Member> planAdd(ZipFile source, String folder, List<Addition> additions, BooleanSupplier cancelled)
            throws IOException {
        if (!folder.isEmpty() && !folder.endsWith("/")) throw new IOException("Invalid ZIP folder path");
        if (additions.isEmpty() || additions.size() > ZipExtraction.ENTRY_LIMIT - source.size()) {
            throw new IOException("ZIP entry limit");
        }
        ZipExtraction.plan(source, cancelled);
        var members = new ArrayList<Member>();
        var existingNames = new HashSet<String>();
        boolean foundFolder = folder.isEmpty();
        var entries = source.entries();
        while (entries.hasMoreElements()) {
            checkCancelled(cancelled);
            ZipEntry entry = entries.nextElement();
            String name = entry.getName();
            if (name.startsWith(folder)) {
                foundFolder = true;
                String relative = name.substring(folder.length());
                int slash = relative.indexOf('/');
                String child = slash < 0 ? relative : relative.substring(0, slash);
                existingNames.add(child.toLowerCase(Locale.ROOT));
            }
            members.add(new Member(entry, copyMetadata(entry, name)));
        }
        if (!foundFolder) throw new IOException("ZIP folder no longer exists");
        for (Addition addition : additions) {
            checkCancelled(cancelled);
            if (!ZipWriter.validName(addition.name()) || !existingNames.add(addition.name().toLowerCase(Locale.ROOT))) {
                throw new IOException("Invalid or duplicate ZIP member name");
            }
            boolean directory = addition.source() == null;
            ZipEntry target = new ZipEntry(folder + addition.name() + (directory ? "/" : ""));
            // Unknown lengths are counted as bytes arrive during writing.
            target.setSize(directory ? 0 : Math.max(0, addition.size()));
            members.add(new Member(null, target, directory ? null : addition));
        }
        ZipExtraction.plan(members.stream().map(Member::target).iterator(), cancelled);
        return members;
    }

    private static ZipEntry copyMetadata(ZipEntry original, String name) throws IOException {
        if (original.isDirectory() && original.getSize() != 0) {
            throw new IOException("Unexpected ZIP directory contents");
        }
        ZipEntry target = new ZipEntry(name);
        target.setSize(original.getSize());
        if (original.getLastModifiedTime() != null) target.setLastModifiedTime(original.getLastModifiedTime());
        if (original.getLastAccessTime() != null) target.setLastAccessTime(original.getLastAccessTime());
        if (original.getCreationTime() != null) target.setCreationTime(original.getCreationTime());
        if (original.getComment() != null) target.setComment(original.getComment());
        return target;
    }

    static void write(ZipFile source, List<Member> members, OutputStream destination, BooleanSupplier cancelled)
            throws IOException {
        try (var output = new ZipOutputStream(destination)) {
            if (source.getComment() != null) output.setComment(source.getComment());
            long total = 0;
            for (Member member : members) {
                checkCancelled(cancelled);
                Addition addition = member.addition();
                ZipEntry target = addition != null && addition.size() < 0
                        ? new ZipEntry(member.target().getName()) : new ZipEntry(member.target());
                output.putNextEntry(target);
                if (member.original() != null && !member.original().isDirectory()) {
                    ZipExtraction.write(source, member.original(), output, cancelled);
                    total += member.original().getSize();
                } else if (addition != null) {
                    total += writeAddition(addition, output, Math.min(ZipExtraction.FILE_LIMIT,
                            ZipExtraction.TOTAL_LIMIT - total), cancelled);
                }
                output.closeEntry();
            }
            checkCancelled(cancelled);
            output.finish();
        }
    }

    private static long writeAddition(Addition addition, OutputStream output, long limit, BooleanSupplier cancelled)
            throws IOException {
        long expected = addition.size();
        if (expected >= 0) limit = Math.min(limit, expected);
        long size = 0;
        byte[] buffer = new byte[65536];
        try (var input = addition.source().open()) {
            if (input == null) throw new IOException("Cannot open file to add");
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkCancelled(cancelled);
                if (count > limit - size) throw new IOException("ZIP source size exceeded");
                output.write(buffer, 0, count);
                size += count;
            }
            if (expected >= 0 && size != expected) throw new IOException("ZIP source size changed");
            return size;
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
    }

    private ZipEdit() {}
}
