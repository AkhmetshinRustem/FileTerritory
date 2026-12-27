package org.fileterritory.android;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import com.antonkarpenko.ffmpegkit.FFmpegKitConfig;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ScratchProvider extends ContentProvider {
    private static final ConcurrentHashMap<Uri, Handle> active = new ConcurrentHashMap<>();

    static final class Handle implements AutoCloseable {
        final PrivateScratch data;
        final Uri uri;
        final boolean writable;

        Handle(Context context, String extension, boolean writable) throws IOException {
            this.writable = writable;
            data = new PrivateScratch(context);
            uri = new Uri.Builder().scheme("content").authority(context.getPackageName() + ".scratch")
                    .appendPath(UUID.randomUUID().toString()).appendPath("data." + extension).build();
            active.put(uri, this);
        }

        String parameter(Context context) {
            return writable ? FFmpegKitConfig.getSafParameterForWrite(context, uri)
                    : FFmpegKitConfig.getSafParameterForRead(context, uri);
        }

        @Override public void close() throws IOException {
            active.remove(uri);
            data.close();
        }
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return "application/octet-stream"; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        var result = new MatrixCursor(columns);
        var handle = active.get(uri);
        if (handle != null) {
            var row = result.newRow();
            for (String column : columns) {
                if (OpenableColumns.DISPLAY_NAME.equals(column)) row.add(uri.getLastPathSegment());
                else if (OpenableColumns.SIZE.equals(column)) {
                    try { row.add(handle.data.size()); } catch (IOException ignored) { row.add(null); }
                } else row.add(null);
            }
        }
        return result;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        var handle = active.get(uri);
        if (handle == null || (!handle.writable && !"r".equals(mode))) throw new FileNotFoundException();
        try { return handle.data.descriptor(getContext(), handle.writable); }
        catch (IOException failure) { throw new FileNotFoundException("Scratch storage unavailable"); }
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { return 0; }
    @Override public int delete(Uri uri, String where, String[] args) { return 0; }
}
