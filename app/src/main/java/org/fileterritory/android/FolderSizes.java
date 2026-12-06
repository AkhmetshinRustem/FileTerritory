package org.fileterritory.android;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import static android.provider.DocumentsContract.Document.*;
import java.util.ArrayDeque;
import java.util.HashSet;

/** Computes logical byte counts without opening files or persisting an index. */
final class FolderSizes {
    enum State { EXACT, PARTIAL, UNAVAILABLE, LIMIT }
    record Result(long bytes, State state, long files, long folders) {
        Result(long bytes, State state) { this(bytes, state, -1, -1); }
    }

    private static final String[] COLUMNS = {COLUMN_DOCUMENT_ID, COLUMN_MIME_TYPE, COLUMN_SIZE};

    static final class Budget {
        private int remaining;

        Budget(int remaining) {
            this.remaining = remaining;
        }

        boolean take() {
            if (remaining == 0) return false;
            remaining--;
            return true;
        }

        boolean exhausted() { return remaining == 0; }
    }

    static Result measure(ContentResolver resolver, Uri root, Budget budget, CancellationSignal cancel) {
        if (!budget.take()) return new Result(0, State.LIMIT);
        String id = DocumentsContract.getDocumentId(root);
        ArrayDeque<String> pending = new ArrayDeque<>();
        HashSet<String> visited = new HashSet<>();
        pending.add(id);
        visited.add(id);
        long total = 0, files = 0, folders = 0;
        boolean partial = false;
        boolean known = false;
        while (!pending.isEmpty()) {
            cancel.throwIfCanceled();
            String directory = pending.removeLast();
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(root, directory);
            try (Cursor rows = resolver.query(children, COLUMNS, null, null, null, cancel)) {
                if (rows == null) {
                    if (directory.equals(id)) return new Result(0, State.UNAVAILABLE);
                    partial = true;
                    continue;
                }
                while (rows.moveToNext()) {
                    cancel.throwIfCanceled();
                    if (!budget.take()) return new Result(total, State.LIMIT, files, folders);
                    String child = rows.getString(0);
                    String mime = rows.getString(1);
                    if (child == null || mime == null) {
                        partial = true;
                        continue;
                    }
                    if (!visited.add(child)) {
                        partial = true;
                        continue;
                    }
                    if (MIME_TYPE_DIR.equals(mime)) {
                        folders++;
                        pending.add(child);
                    } else {
                        files++;
                        if (rows.isNull(2) || rows.getLong(2) < 0) {
                            partial = true;
                            continue;
                        }
                        long size = rows.getLong(2);
                        if (Long.MAX_VALUE - total < size) return new Result(total, State.LIMIT, files, folders);
                        total += size;
                        known = true;
                    }
                }
            } catch (RuntimeException failure) {
                cancel.throwIfCanceled();
                if (directory.equals(id) && !known && files == 0 && folders == 0) return new Result(0, State.UNAVAILABLE);
                partial = true;
            }
        }
        return new Result(total, !partial ? State.EXACT : known ? State.PARTIAL : State.UNAVAILABLE, files, folders);
    }

    static String label(Context context, Result size) {
        if (size == null) return context.getString(R.string.size_calculating);
        return switch (size.state()) {
            case EXACT -> Formatter.formatFileSize(context, size.bytes());
            case PARTIAL -> context.getString(R.string.size_partial, Formatter.formatFileSize(context, size.bytes()));
            case LIMIT -> size.bytes() == 0 ? context.getString(R.string.size_scan_limit)
                    : context.getString(R.string.size_partial, Formatter.formatFileSize(context, size.bytes()));
            case UNAVAILABLE -> context.getString(R.string.unknown);
        };
    }

    private FolderSizes() {}
}

