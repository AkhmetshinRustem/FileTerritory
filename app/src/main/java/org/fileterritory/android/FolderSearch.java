package org.fileterritory.android;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

final class FolderSearch {
    static final int MAX_ITEMS = 20_000;
    static final int MAX_MATCHES = 250;
    private static final int MAX_DEPTH = 64;

    record Entry<T>(String id, String name, boolean directory, T value) {}
    record Content(String snippet, int page) {}
    record Match<T>(Entry<T> entry, Entry<T> parent, String path, Content content) {
        Match(Entry<T> entry, Entry<T> parent, String path) { this(entry, parent, path, null); }
    }
    record Result<T>(List<Match<T>> matches, boolean limited, int inaccessible) {}
    record Batch<T>(List<Entry<T>> entries, int scanned, boolean limited) {}
    enum Kind { ALL, FILES, FOLDERS }
    record Options(Kind kind, boolean exact, boolean recursive, boolean contents) {}
    record Progress(int scanned, int matches) {}
    private record Folder<T>(Entry<T> entry, Folder<T> parent, int depth) {}
    interface Read<T> { Batch<T> children(Entry<T> folder, int remaining) throws IOException; }
    interface MatchContents<T> { Content find(Entry<T> entry) throws IOException; }

    static <T> Result<T> find(Entry<T> root, String query, Read<T> store, Runnable checkCancelled) {
        return find(root, query, new Options(Kind.ALL, false, true, false), store, checkCancelled, ignored -> {}, ignored -> null);
    }

    static <T> Result<T> find(Entry<T> root, String query, Options options, Read<T> store, Runnable checkCancelled,
            java.util.function.Consumer<Progress> progress) {
        return find(root, query, options, store, checkCancelled, progress, ignored -> null);
    }

    static <T> Result<T> find(Entry<T> root, String query, Options options, Read<T> store, Runnable checkCancelled,
            java.util.function.Consumer<Progress> progress, MatchContents<T> contents) {
        var folders = new ArrayDeque<Folder<T>>();
        var known = new HashSet<String>();
        var matches = new ArrayList<Match<T>>();
        String needle = query.toLowerCase(Locale.ROOT);
        folders.add(new Folder<>(root, null, 0));
        known.add(root.id());
        int scanned = 0, inaccessible = 0;
        boolean limited = false;
        while (!folders.isEmpty()) {
            checkCancelled.run();
            Folder<T> folder = folders.removeFirst();
            if (scanned >= MAX_ITEMS) return new Result<>(matches, true, inaccessible);
            Batch<T> batch;
            try {
                batch = store.children(folder.entry(), MAX_ITEMS - scanned);
            } catch (IOException failure) {
                inaccessible++;
                continue;
            }
            scanned += batch.scanned();
            limited |= batch.limited();
            for (Entry<T> child : batch.entries()) {
                checkCancelled.run();
                if (!known.add(child.id())) continue;
                String name = child.name().toLowerCase(Locale.ROOT);
                boolean type = options.kind() == Kind.ALL || child.directory() == (options.kind() == Kind.FOLDERS);
                boolean nameMatches = type && (options.exact() ? name.equals(needle) : name.contains(needle));
                Content hit = null;
                if (type && options.contents() && !nameMatches && !child.directory()) {
                    progress.accept(new Progress(scanned, matches.size()));
                    try { hit = contents.find(child); }
                    catch (IOException unavailable) { inaccessible++; }
                    checkCancelled.run();
                }
                if (nameMatches || hit != null) {
                    matches.add(new Match<>(child, folder.entry(), path(folder, child.name()), hit));
                    if (matches.size() == MAX_MATCHES) return new Result<>(matches, true, inaccessible);
                }
                if (child.directory() && options.recursive()) {
                    if (folder.depth() < MAX_DEPTH) folders.add(new Folder<>(child, folder, folder.depth() + 1));
                    else limited = true;
                }
            }
            progress.accept(new Progress(scanned, matches.size()));
        }
        return new Result<>(matches, limited, inaccessible);
    }

    private static String path(Folder<?> folder, String name) {
        var path = new ArrayDeque<String>();
        path.add(name);
        while (folder.parent() != null) {
            path.addFirst(folder.entry().name());
            folder = folder.parent();
        }
        return String.join("/", path);
    }

    private FolderSearch() {}
}
