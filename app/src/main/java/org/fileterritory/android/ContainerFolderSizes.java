package org.fileterritory.android;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.HashSet;

final class ContainerFolderSizes {
    interface DirectoryReader {
        FatRoot.Listing read(FatRoot.Entry directory) throws IOException, GeneralSecurityException;
    }

    static FolderSizes.Result measure(FatRoot.Entry root, DirectoryReader reader, FolderSizes.Budget items,
            FolderSizes.Budget directories, Runnable checkCancelled) {
        if (!validDirectory(root)) return result(0, FolderSizes.State.UNAVAILABLE);
        if (items.exhausted()) return result(0, FolderSizes.State.LIMIT);
        var pending = new ArrayDeque<FatRoot.Entry>();
        var visited = new HashSet<Long>();
        pending.add(root);
        visited.add(root.cluster());
        long total = 0, files = 0, folders = 0;
        boolean incomplete = false;
        boolean knownSize = false;
        while (!pending.isEmpty()) {
            checkCancelled.run();
            if (!directories.take()) return new FolderSizes.Result(total, FolderSizes.State.LIMIT, files, folders);
            FatRoot.Listing listing;
            try {
                listing = reader.read(pending.removeLast());
            } catch (IOException | GeneralSecurityException failure) {
                incomplete = true;
                continue;
            }
            incomplete |= listing.truncated();
            for (FatRoot.Entry entry : listing.entries()) {
                checkCancelled.run();
                if (!items.take()) return new FolderSizes.Result(total, FolderSizes.State.LIMIT, files, folders);
                if (entry.directory()) {
                    folders++;
                    if (validDirectory(entry) && visited.add(entry.cluster())) pending.add(entry);
                    else incomplete = true;
                } else {
                    files++;
                    if (entry.size() < 0) {
                        incomplete = true;
                        continue;
                    }
                    if (Long.MAX_VALUE - total < entry.size()) return new FolderSizes.Result(total, FolderSizes.State.LIMIT, files, folders);
                    total += entry.size();
                    knownSize = true;
                }
            }
        }
        var state = !incomplete ? FolderSizes.State.EXACT
                : knownSize ? FolderSizes.State.PARTIAL : FolderSizes.State.UNAVAILABLE;
        if (state == FolderSizes.State.UNAVAILABLE && files == 0 && folders == 0) return result(total, state);
        return new FolderSizes.Result(total, state, files, folders);
    }

    private static boolean validDirectory(FatRoot.Entry entry) {
        return (entry.cluster() & 0x0000ffffffffffffL) >= 2;
    }

    private static FolderSizes.Result result(long bytes, FolderSizes.State state) {
        return new FolderSizes.Result(bytes, state);
    }

    private ContainerFolderSizes() {}
}
