package org.fileterritory.android;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

final class ContainerExportPlan {
    private static final int MAX_ITEMS = 20_000;
    private static final int MAX_DEPTH = 128;

    record Item(int parent, FatRoot.Entry entry) {}

    static List<Item> collect(List<FatRoot.Entry> selected, ContainerFolderSizes.DirectoryReader read,
            BooleanSupplier cancelled) throws IOException, GeneralSecurityException {
        var result = new ArrayList<Item>();
        append(selected, -1, 0, read, cancelled, new HashSet<>(), result);
        return result;
    }

    private static void append(List<FatRoot.Entry> entries, int parent, int depth,
            ContainerFolderSizes.DirectoryReader read, BooleanSupplier cancelled,
            HashSet<Long> ancestors, ArrayList<Item> output) throws IOException, GeneralSecurityException {
        var names = new HashSet<String>();
        for (FatRoot.Entry entry : entries) {
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
            if (output.size() >= MAX_ITEMS || !ZipWriter.validName(entry.name())
                    || !names.add(entry.name().toLowerCase(Locale.ROOT))) {
                throw new IOException("Unsafe name or export too large");
            }
            int index = output.size();
            output.add(new Item(parent, entry));
            if (!entry.directory()) continue;
            if (depth >= MAX_DEPTH || (entry.cluster() & 0x0000ffffffffffffL) < 2 || !ancestors.add(entry.cluster())) {
                throw new IOException("Invalid directory");
            }
            FatRoot.Listing listing = read.read(entry);
            if (listing.truncated()) throw new IOException("Incomplete directory");
            append(listing.entries(), index, depth + 1, read, cancelled, ancestors, output);
            ancestors.remove(entry.cluster());
        }
    }

    private ContainerExportPlan() {}
}
