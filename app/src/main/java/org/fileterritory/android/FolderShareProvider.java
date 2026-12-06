package org.fileterritory.android;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class FolderShareProvider extends ContentProvider {
    private static final String MIME = "application/zip";
    private static final long SHARE_LIFETIME_MS = TimeUnit.HOURS.toMillis(1);
    private static final int MAX_SHARES = 8;
    private static final LinkedHashMap<String, SharedZip> shares = new LinkedHashMap<>();
    private record SharedZip(String name, List<ZipWriter.Item> items, long expires) {}

    private final ThreadPoolExecutor streams = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2));

    static Uri prepare(Context context, String name, List<ZipWriter.Item> items) {
        String id = UUID.randomUUID().toString();
        synchronized (shares) {
            long now = SystemClock.elapsedRealtime();
            shares.values().removeIf(share -> share.expires() <= now);
            if (shares.size() >= MAX_SHARES) shares.remove(shares.keySet().iterator().next());
            shares.put(id, new SharedZip(name, List.copyOf(items), now + SHARE_LIFETIME_MS));
        }
        return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".shares")
                .appendPath(id).build();
    }

    private static SharedZip find(Uri uri) {
        if (uri.getPathSegments().size() != 1) return null;
        synchronized (shares) {
            shares.values().removeIf(share -> share.expires() <= SystemClock.elapsedRealtime());
            return shares.get(uri.getLastPathSegment());
        }
    }

    @Override public boolean onCreate() {
        streams.allowCoreThreadTimeOut(true);
        return true;
    }
    @Override public String getType(Uri uri) { return find(uri) == null ? null : MIME; }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sortOrder) {
        String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        var cursor = new MatrixCursor(columns, 1);
        SharedZip share = find(uri);
        if (share != null) {
            Object[] row = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = share.name();
            }
            cursor.addRow(row);
        }
        return cursor;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        SharedZip share = find(uri);
        if (!"r".equals(mode) || share == null) throw new FileNotFoundException("Share unavailable");
        ParcelFileDescriptor[] pipe;
        try { pipe = ParcelFileDescriptor.createReliablePipe(); }
        catch (IOException failure) { throw new FileNotFoundException("Cannot open ZIP stream"); }
        try {
            streams.execute(() -> writeZip(share, pipe[1]));
            return pipe[0];
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            try { pipe[0].close(); } catch (IOException ignored) {}
            try { pipe[1].close(); } catch (IOException ignored) {}
            throw new FileNotFoundException("ZIP sharing is busy");
        }
    }

    private static void writeZip(SharedZip share, ParcelFileDescriptor descriptor) {
        var output = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor);
        try {
            ZipWriter.write(output, share.items(), () -> false);
        } catch (IOException | RuntimeException failure) {
            try { descriptor.closeWithError("Cannot complete ZIP share"); } catch (IOException ignored) {}
        } finally {
            try { output.close(); } catch (IOException ignored) {}
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
