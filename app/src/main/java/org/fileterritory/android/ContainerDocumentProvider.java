package org.fileterritory.android;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ContainerDocumentProvider extends ContentProvider {
    private static final String AUTHORITY = "org.fileterritory.android.container";
    private static final long PDF_MEMORY_LIMIT = 64L * 1024 * 1024;
    private record Document(ContainerHeader.Session session, FatRoot.Entry folder, FatRoot.Entry entry, long revision) {}
    private static final ConcurrentHashMap<String, Document> documents = new ConcurrentHashMap<>();
    private Handler reader;

    static Uri register(ContainerHeader.Session session, FatRoot.Entry folder, FatRoot.Entry entry) {
        String id = UUID.randomUUID().toString();
        documents.put(id, new Document(session, folder, entry, session.revision()));
        return new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(id).build();
    }

    static void remove(Uri uri) { documents.remove(uri.getLastPathSegment()); }
    static boolean isContainer(Uri uri) { return uri != null && AUTHORITY.equals(uri.getAuthority()); }

    static boolean canReplace(Uri uri) {
        Document document = find(uri);
        return document != null && (document.folder() == null || !document.folder().readOnly())
                && document.session().canReplace(document.entry());
    }

    static boolean acceptsSize(Uri uri, int size) {
        Document document = find(uri);
        return document != null && (document.entry().size() == size || document.session().canResize());
    }

    static boolean available(Uri uri) { return find(uri) != null; }

    static boolean replace(Uri uri, byte[] data, byte[] expected)
            throws IOException, java.security.GeneralSecurityException {
        Document document = find(uri);
        if (document == null) throw new IOException("Container closed");
        synchronized (document.session()) {
            if (document.revision() != document.session().revision()) return false;
            if (data.length == document.entry().size() && data.length == document.entry().initialized()) {
                return document.session().replaceSameSize(document.folder(), document.entry(), data, expected);
            }
            FatRoot.Entry updated = document.session().resize(document.folder(), document.entry(), data, expected);
            if (updated == null) return false;
            documents.replace(uri.getLastPathSegment(), document,
                    new Document(document.session(), document.folder(), updated, document.session().revision()));
            return true;
        }
    }

    static com.tom_roush.pdfbox.io.MemoryUsageSetting pdfMemory() {
        return com.tom_roush.pdfbox.io.MemoryUsageSetting.setupMainMemoryOnly(PDF_MEMORY_LIMIT);
    }

    @Override public boolean onCreate() {
        HandlerThread thread = new HandlerThread("container-documents");
        thread.start();
        reader = new Handler(thread.getLooper());
        return true;
    }

    private static Document find(Uri uri) {
        if (!isContainer(uri) || uri.getPathSegments().size() != 1) return null;
        Document document = documents.get(uri.getLastPathSegment());
        return document != null && document.revision() == document.session().revision() ? document : null;
    }

    @Override public String getType(Uri uri) {
        Document document = find(uri);
        return document == null ? null : FileTypes.mime(document.entry().name(), null);
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        Document document = find(uri);
        String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor cursor = new MatrixCursor(columns);
        if (document != null) {
            var row = cursor.newRow();
            for (String column : columns) {
                row.add(switch (column) {
                    case OpenableColumns.DISPLAY_NAME -> document.entry().name();
                    case OpenableColumns.SIZE -> document.entry().size();
                    default -> null;
                });
            }
        }
        return cursor;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Document document = find(uri);
        if (!"r".equals(mode) || document == null) throw new FileNotFoundException("Container document unavailable");
        try {
            var file = new ContainerMediaSource(document.session(), document.entry());
            try {
                return getContext().getSystemService(StorageManager.class).openProxyFileDescriptor(
                        ParcelFileDescriptor.MODE_READ_ONLY, new ProxyFileDescriptorCallback() {
                            @Override public long onGetSize() { return file.getSize(); }
                            @Override public int onRead(long offset, int size, byte[] data) throws ErrnoException {
                                try {
                                    synchronized (document.session()) {
                                        if (document.revision() != document.session().revision()) throw new IOException("Entry changed");
                                        return Math.max(0, file.readAt(offset, data, 0, size));
                                    }
                                }
                                catch (IOException failure) { throw new ErrnoException("read", OsConstants.EIO, failure); }
                            }
                            @Override public void onRelease() { file.close(); }
                        }, reader);
            } catch (IOException | RuntimeException failure) {
                file.close();
                throw failure;
            }
        } catch (IOException | RuntimeException failure) {
            var unavailable = new FileNotFoundException("Cannot open container document");
            unavailable.initCause(failure);
            throw unavailable;
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
