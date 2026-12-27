package org.fileterritory.android;

import android.content.ContentResolver;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsProvider;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/** Connects active network sessions to the same document tree as local storage. */
public final class RemoteDocumentsProvider extends DocumentsProvider {
    static final String AUTHORITY = "org.fileterritory.android.remote";
    private static final long STAGE_LIMIT = 2L << 30;
    private static final String[] COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};
    private static final Map<String, Mount> mounted = new ConcurrentHashMap<>();
    private record Mount(String label, RemoteStorage storage, com.jcraft.jsch.Session ssh, Map<String, RemoteStorage.Entry> entries) {}
    private record Location(String root, String path, Mount mount) {}
    private Handler disk;

    static Uri register(String name, RemoteStorage storage, com.jcraft.jsch.Session ssh) {
        String root = UUID.randomUUID().toString();
        mounted.put(root, new Mount(name, storage, ssh, new HashMap<>()));
        return DocumentsContract.buildDocumentUriUsingTree(DocumentsContract.buildTreeDocumentUri(AUTHORITY, root), root);
    }

    static void show(android.app.Activity activity, String name, RemoteStorage storage, com.jcraft.jsch.Session ssh) {
        Uri root = register(name, storage, ssh);
        try {
            activity.startActivity(new android.content.Intent(activity, MainActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.OPEN_FOLDER, storage instanceof SftpStorage sftp && !sftp.home().isEmpty()
                            ? DocumentsContract.buildDocumentUriUsingTree(root, DocumentsContract.getTreeDocumentId(root) + ":" + sftp.home())
                            : root));
            activity.finish();
        } catch (RuntimeException failure) {
            release(root);
            throw failure;
        }
    }

    static boolean isRemote(Uri uri) { return uri != null && AUTHORITY.equals(uri.getAuthority()); }
    static MainActivity.Tab folderTab(Uri uri, String label) {
        if (isRemote(uri)) {
            try {
                var item = location(DocumentsContract.getDocumentId(uri));
                var root = DocumentsContract.buildDocumentUriUsingTree(uri, item.root());
                var tab = new MainActivity.Tab(root, item.mount().label());
                String path = "";
                if (!item.path().isEmpty()) for (String part : item.path().split("/")) {
                    path = path.isEmpty() ? part : path + "/" + part;
                    tab.path.add(DocumentsContract.buildDocumentUriUsingTree(uri, id(item, path)));
                    tab.names.add(part);
                }
                return tab;
            } catch (FileNotFoundException ignored) {
                // The session may have closed while the activity was being recreated.
            }
        }
        return new MainActivity.Tab(uri, label);
    }

    static int mountedCount() { return mounted.size(); }

    static byte[] thumbnailBytes(Uri uri, int limit) throws IOException {
        var item = location(DocumentsContract.getDocumentId(uri));
        synchronized (item.mount()) {
            class Buffer extends java.io.ByteArrayOutputStream {
                void wipe() { java.util.Arrays.fill(buf, (byte) 0); }
            }
            var buffer = new Buffer();
            try {
                item.mount().storage().downloadTo(item.path(), buffer, limit);
                return buffer.toByteArray();
            } finally { buffer.wipe(); }
        }
    }

    static boolean sameMount(Uri first, Uri second) {
        return isRemote(first) && isRemote(second)
                && DocumentsContract.getTreeDocumentId(first).equals(DocumentsContract.getTreeDocumentId(second));
    }

    static com.jcraft.jsch.Session ssh(Uri uri) {
        if (!isRemote(uri)) return null;
        var mount = mounted.get(DocumentsContract.getTreeDocumentId(uri));
        return mount == null ? null : mount.ssh();
    }

    static void release(Uri uri) {
        if (!isRemote(uri)) return;
        var mount = mounted.remove(DocumentsContract.getTreeDocumentId(uri));
        if (mount != null) new Thread(() -> {
            synchronized (mount) {
                try { mount.storage().close(); }
                finally { if (mount.ssh() != null) mount.ssh().disconnect(); }
            }
        }, "remote-unmount").start();
    }

    @Override public boolean onCreate() {
        var worker = new HandlerThread("remote-document-files");
        worker.start();
        disk = new Handler(worker.getLooper());
        return true;
    }

    @Override public Cursor queryRoots(String[] projection) {
        var result = new MatrixCursor(projection == null ? new String[]{DocumentsContract.Root.COLUMN_ROOT_ID,
                DocumentsContract.Root.COLUMN_DOCUMENT_ID, DocumentsContract.Root.COLUMN_TITLE, DocumentsContract.Root.COLUMN_FLAGS,
                DocumentsContract.Root.COLUMN_ICON} : projection);
        mounted.forEach((id, mount) -> result.newRow().add(DocumentsContract.Root.COLUMN_ROOT_ID, id)
                .add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, id)
                .add(DocumentsContract.Root.COLUMN_TITLE, mount.label())
                .add(DocumentsContract.Root.COLUMN_ICON, R.drawable.ic_ui_network)
                .add(DocumentsContract.Root.COLUMN_FLAGS, mount.storage() instanceof CloudStorage ? 0 : DocumentsContract.Root.FLAG_SUPPORTS_CREATE));
        return result;
    }

    private static Location location(String id) throws FileNotFoundException {
        if (id == null) throw new FileNotFoundException("Invalid network document");
        int colon = id.indexOf(':');
        String root = colon < 0 ? id : id.substring(0, colon);
        Mount mount = mounted.get(root);
        if (mount == null) throw new FileNotFoundException("Network connection closed");
        String path = colon < 0 ? "" : id.substring(colon + 1);
        try { RemoteStorage.checkPath(path); }
        catch (IOException failure) { throw unavailable(failure); }
        return new Location(root, path, mount);
    }

    private static String id(Location location, String path) { return path.isEmpty() ? location.root() : location.root() + ":" + path; }
    private static String parent(String path) { int slash = path.lastIndexOf('/'); return slash < 0 ? "" : path.substring(0, slash); }
    private static String name(String path) { return path.substring(path.lastIndexOf('/') + 1); }

    private static List<RemoteStorage.Entry> list(Location location, String folder) throws IOException {
        var entries = location.mount().storage().list(folder);
        var cache = location.mount().entries();
        if (cache.size() > 30_000) cache.clear();
        cache.keySet().removeIf(path -> parent(path).equals(folder));
        for (var entry : entries) cache.put(RemoteStorage.child(folder, entry.name()), entry);
        return entries;
    }

    private static RemoteStorage.Entry stat(Location location) throws IOException {
        if (location.path().isEmpty()) return new RemoteStorage.Entry(location.mount().label(), true, 0, 0);
        var cached = location.mount().entries().get(location.path());
        if (cached == null) {
            list(location, parent(location.path()));
            cached = location.mount().entries().get(location.path());
        }
        if (cached == null) throw new FileNotFoundException("Network document unavailable");
        return cached;
    }

    private void include(MatrixCursor result, Location location, String path, RemoteStorage.Entry entry) {
        int flags = entry.directory() ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE;
        if (!path.isEmpty()) flags |= Document.FLAG_SUPPORTS_RENAME | Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_MOVE;
        if (location.mount().storage() instanceof CloudStorage) flags = 0;
        result.newRow().add(Document.COLUMN_DOCUMENT_ID, id(location, path)).add(Document.COLUMN_DISPLAY_NAME, entry.name())
                .add(Document.COLUMN_MIME_TYPE, entry.directory() ? Document.MIME_TYPE_DIR : FileTypes.mime(entry.name(), null))
                .add(Document.COLUMN_SIZE, entry.directory() || entry.size() < 0 ? null : entry.size())
                .add(Document.COLUMN_LAST_MODIFIED, entry.modified()).add(Document.COLUMN_FLAGS, flags);
    }

    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        var location = location(id);
        synchronized (location.mount()) {
            var result = new MatrixCursor(projection == null ? COLUMNS : projection);
            try { include(result, location, location.path(), stat(location)); }
            catch (IOException failure) { throw unavailable(failure); }
            return result;
        }
    }

    @Override public Cursor queryChildDocuments(String id, String[] projection, String sort) throws FileNotFoundException {
        var location = location(id);
        synchronized (location.mount()) {
            var result = new MatrixCursor(projection == null ? COLUMNS : projection);
            try {
                for (var entry : list(location, location.path())) include(result, location,
                        RemoteStorage.child(location.path(), entry.name()), entry);
            } catch (IOException failure) { throw unavailable(failure); }
            return result;
        }
    }

    @Override public boolean isChildDocument(String parent, String child) {
        try {
            var a = location(parent);
            var b = location(child);
            return a.mount() == b.mount() && !a.path().equals(b.path()) && (a.path().isEmpty() || b.path().startsWith(a.path() + "/"));
        } catch (FileNotFoundException missing) { return false; }
    }

    @Override public String createDocument(String parentId, String mime, String title) throws FileNotFoundException {
        var parent = location(parentId);
        synchronized (parent.mount()) {
            if (!RemoteStorage.validName(title)) throw new FileNotFoundException("Invalid file name");
            String path = RemoteStorage.child(parent.path(), title);
            try {
                var storage = parent.mount().storage();
                if (Document.MIME_TYPE_DIR.equals(mime)) storage.mkdir(path);
                else storage.upload(parent.path(), title, InputStream.nullInputStream(), () -> false, ignored -> {});
                parent.mount().entries().put(path, new RemoteStorage.Entry(title, Document.MIME_TYPE_DIR.equals(mime), 0, System.currentTimeMillis()));
                return id(parent, path);
            } catch (IOException failure) { throw unavailable(failure); }
        }
    }

    @Override public void deleteDocument(String id) throws FileNotFoundException {
        var item = location(id);
        synchronized (item.mount()) {
            try {
                RemoteStorage.checkMember(item.path());
                item.mount().storage().deleteTree(item.path(), stat(item).directory());
                item.mount().entries().keySet().removeIf(path -> path.equals(item.path()) || path.startsWith(item.path() + "/"));
            } catch (IOException failure) { throw unavailable(failure); }
        }
    }

    @Override public String renameDocument(String document, String title) throws FileNotFoundException {
        if (!RemoteStorage.validName(title)) throw new FileNotFoundException("Invalid file name");
        var item = location(document);
        return move(item, parent(item.path()), title);
    }

    @Override public String moveDocument(String document, String from, String destination) throws FileNotFoundException {
        var item = location(document);
        var source = location(from);
        var target = location(destination);
        if (item.mount() != target.mount() || item.mount() != source.mount() || !parent(item.path()).equals(source.path())) {
            throw new FileNotFoundException("Move requires a single server");
        }
        return move(item, target.path(), name(item.path()));
    }

    private static String move(Location item, String folder, String title) throws FileNotFoundException {
        synchronized (item.mount()) {
            try {
                RemoteStorage.checkMember(item.path());
                String target = RemoteStorage.child(folder, title);
                if (item.path().equals(target)) return id(item, target);
                if (target.startsWith(item.path() + "/")) throw new IOException("Folder cannot be moved into itself");
                item.mount().storage().rename(item.path(), target);
                item.mount().entries().clear();
                return id(item, target);
            } catch (IOException failure) { throw unavailable(failure); }
        }
    }

    static void write(Uri uri, InputStream input, BooleanSupplier cancelled, LongConsumer progress) throws IOException {
        replace(location(DocumentsContract.getDocumentId(uri)), input, cancelled, progress);
    }

    static InputStream openTransferInput(ContentResolver resolver, Uri uri, Uri destination) throws IOException {
        if (isRemote(uri) && (destination == null || !sameMount(uri, destination))) {
            var item = location(DocumentsContract.getDocumentId(uri));
            var storage = item.mount().storage();
            if (storage instanceof SmbStorage || storage instanceof SftpStorage || storage instanceof CloudStorage) return storage.open(item.path());
        }
        return resolver.openInputStream(uri);
    }

    static OutputStream openOutput(ContentResolver resolver, Uri destination, String mode) throws IOException {
        if (!isRemote(destination)) return resolver.openOutputStream(destination, mode);
        var descriptor = resolver.openFileDescriptor(destination, mode);
        if (descriptor == null) throw new IOException("Network destination unavailable");
        return new ParcelFileDescriptor.AutoCloseOutputStream(descriptor) {
            private boolean closed;
            @Override public void close() throws IOException {
                if (closed) return;
                closed = true;
                try { getFD().sync(); } finally { super.close(); }
            }
        };
    }

    private static void replace(Location item, InputStream input, BooleanSupplier cancelled, LongConsumer progress) throws IOException {
        synchronized (item.mount()) {
            RemoteStorage.checkMember(item.path());
            if (stat(item).directory()) throw new IOException("Cannot write to a folder");
            var storage = item.mount().storage();
            String folder = parent(item.path());
            String stagedName = ".fileterritory-" + UUID.randomUUID();
            String staged = RemoteStorage.child(folder, stagedName);
            String backup = RemoteStorage.child(folder, ".fileterritory-backup-" + UUID.randomUUID());
            storage.upload(folder, stagedName, input, cancelled, progress);
            boolean committed = false;
            boolean originalMoved = false;
            try {
                RemoteStorage.checkCancelled(cancelled);
                storage.rename(item.path(), backup);
                originalMoved = true;
                storage.rename(staged, item.path());
                committed = true;
            } catch (IOException failure) {
                if (originalMoved) try { storage.rename(backup, item.path()); }
                catch (IOException restore) { failure.addSuppressed(restore); }
                throw failure;
            } finally {
                item.mount().entries().remove(item.path());
                try { storage.delete(committed ? backup : staged, false); } catch (IOException ignored) {}
            }
        }
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        var item = location(id);
        if (!mode.equals("r") && item.mount().storage() instanceof CloudStorage) throw new FileNotFoundException("Read only");
        PrivateScratch local = null;
        try {
            if (!List.of("r", "w", "wt", "rw", "rwt").contains(mode)) throw new IOException("Unsupported mode");
            local = new PrivateScratch(getContext());
            synchronized (item.mount()) {
                if (stat(item).directory()) throw new IOException("Not a file");
                if (mode.equals("r") || mode.equals("rw")) {
                    try (var output = local.output()) {
                        item.mount().storage().downloadTo(item.path(), output, STAGE_LIMIT);
                    }
                }
            }
            if (signal != null) signal.throwIfCanceled();
            return proxy(item, local, mode);
        } catch (IOException | RuntimeException failure) {
            if (local != null) try { local.close(); } catch (IOException ignored) {}
            throw unavailable(failure);
        }
    }

    private ParcelFileDescriptor proxy(Location item, PrivateScratch local, String mode) throws IOException {
        boolean readOnly = mode.equals("r");
        return getContext().getSystemService(StorageManager.class).openProxyFileDescriptor(
                readOnly ? ParcelFileDescriptor.MODE_READ_ONLY : ParcelFileDescriptor.MODE_READ_WRITE,
                new ProxyFileDescriptorCallback() {
                private boolean dirty = !readOnly && !mode.equals("rw");
                @Override public long onGetSize() throws ErrnoException {
                    try { return local.size(); } catch (IOException failure) { throw ioError("size", failure); }
                }
                @Override public int onRead(long offset, int size, byte[] data) throws ErrnoException {
                    try { return local.transfer(offset, data, 0, size, false); }
                    catch (IOException failure) { throw ioError("read", failure); }
                }
                @Override public int onWrite(long offset, int size, byte[] data) throws ErrnoException {
                    try {
                        if (offset < 0 || offset > STAGE_LIMIT - size) throw new IOException("Network staging limit");
                        local.transfer(offset, data, 0, size, true);
                        dirty = true;
                        return size;
                    } catch (IOException failure) { throw ioError("write", failure); }
                }
                @Override public void onFsync() throws ErrnoException {
                    if (!dirty) return;
                    try (var input = local.input()) {
                        replace(item, input, () -> false, ignored -> {});
                        dirty = false;
                    } catch (IOException failure) { throw ioError("upload", failure); }
                }
                @Override public void onRelease() {
                    try { onFsync(); } catch (ErrnoException failure) {
                        // The descriptor has already been released. Keep private paths out of logcat.
                    } finally {
                        try { local.close(); } catch (IOException ignored) {}
                    }
                }
            }, disk);
    }

    private static ErrnoException ioError(String operation, IOException failure) {
        return new ErrnoException(operation, OsConstants.EIO, failure);
    }

    private static FileNotFoundException unavailable(Throwable failure) {
        var result = new FileNotFoundException(failure.getMessage());
        result.initCause(failure);
        return result;
    }
}
