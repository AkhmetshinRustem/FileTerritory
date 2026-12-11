package org.fileterritory.android;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Private-to-the-app document bridge for the primary shared storage volume. */
public final class LocalDocumentsProvider extends DocumentsProvider {
    static final String AUTHORITY="org.fileterritory.android.local";
    private static final String[] DOCUMENT_COLUMNS={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED,DocumentsContract.Document.COLUMN_FLAGS};
    @Override public boolean onCreate(){return true;}
    private static String volumeId(String id) {
        int split = id.indexOf(':');
        return split < 0 ? id : id.substring(0, split);
    }

    static boolean sameVolume(android.net.Uri source, android.net.Uri destination) {
        return volumeId(DocumentsContract.getDocumentId(source)).equals(
                volumeId(DocumentsContract.getDocumentId(destination)));
    }

    private File root(String volume) throws IOException {
        File root = StorageVolumes.root(getContext(), volume);
        if (root == null) throw new FileNotFoundException("Storage unavailable");
        return root.getCanonicalFile();
    }

    private File resolve(String id) throws FileNotFoundException {
        if (!Environment.isExternalStorageManager()) throw new FileNotFoundException("Storage access not granted");
        try {
            String volume = volumeId(id);
            File root = root(volume);
            if (id.equals(volume)) return root;
            File file = new File(root, id.substring(volume.length() + 1)).getCanonicalFile();
            if (!file.getPath().startsWith(root.getPath() + File.separator)) {
                throw new FileNotFoundException("Outside storage");
            }
            return file;
        } catch (IOException failure) {
            throw new FileNotFoundException("Storage path unavailable");
        }
    }

    private String id(File file, String volume) throws FileNotFoundException {
        try {
            return idWithin(file, volume, root(volume));
        } catch (IOException failure) {
            throw new FileNotFoundException("Storage path unavailable");
        }
    }

    private static String idWithin(File file, String volume, File root) throws FileNotFoundException {
        try {
            File canonical = file.getCanonicalFile();
            if (canonical.equals(root)) return volume;
            String path = canonical.getPath();
            if (!path.startsWith(root.getPath() + File.separator)) throw new FileNotFoundException();
            return volume + ":" + path.substring(root.getPath().length() + 1);
        } catch (IOException failure) {
            throw new FileNotFoundException("Storage path unavailable");
        }
    }

    private String mime(File file) {
        return file.isDirectory() ? DocumentsContract.Document.MIME_TYPE_DIR : FileTypes.mime(file.getName(), null);
    }
    private void include(MatrixCursor cursor, File file, String volume, File volumeRoot) throws FileNotFoundException {
        String id = idWithin(file, volume, volumeRoot);
        int flags = 0;
        if (!id.equals(volume) && file.getParentFile().canWrite()) {
            flags |= DocumentsContract.Document.FLAG_SUPPORTS_RENAME | DocumentsContract.Document.FLAG_SUPPORTS_DELETE
                    | DocumentsContract.Document.FLAG_SUPPORTS_MOVE;
        }
        if (file.canWrite()) {
            flags |= file.isDirectory() ? DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                    : DocumentsContract.Document.FLAG_SUPPORTS_WRITE;
        }
        MatrixCursor.RowBuilder row = cursor.newRow();
        row.add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, id);
        row.add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, file.getName());
        row.add(DocumentsContract.Document.COLUMN_MIME_TYPE, mime(file));
        row.add(DocumentsContract.Document.COLUMN_SIZE, file.isFile() ? file.length() : null);
        row.add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, file.lastModified());
        row.add(DocumentsContract.Document.COLUMN_FLAGS, flags);
    }

    @Override public Cursor queryRoots(String[] projection){return new MatrixCursor(projection==null?new String[]{DocumentsContract.Root.COLUMN_ROOT_ID}:projection);}
    @Override public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        File file = resolve(documentId);
        if (!file.exists()) throw new FileNotFoundException();
        String volume = volumeId(documentId);
        MatrixCursor row = new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
        include(row, file, volume, mountedRoot(volume));
        return row;
    }

    @Override public Cursor queryChildDocuments(String parentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        File dir = resolve(parentId);
        File[] files = dir.listFiles();
        if (files == null) throw new FileNotFoundException("Cannot list directory");
        String volume = volumeId(parentId);
        File volumeRoot = mountedRoot(volume);
        MatrixCursor rows = new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
        for (File file : files) {
            if (java.nio.file.Files.isSymbolicLink(file.toPath())) continue;
            try { include(rows, file, volume, volumeRoot); }
            catch (FileNotFoundException ignored) { }
        }
        return rows;
    }

    private File mountedRoot(String volume) throws FileNotFoundException {
        try { return root(volume); }
        catch (IOException failure) { throw new FileNotFoundException("Storage unavailable"); }
    }

    @Override public boolean isChildDocument(String parentId,String childId){try{File p=resolve(parentId),c=resolve(childId);return c.getPath().startsWith(p.getPath()+File.separator);}catch(FileNotFoundException e){return false;}}
    @Override public ParcelFileDescriptor openDocument(String documentId,String mode,android.os.CancellationSignal signal) throws FileNotFoundException {return ParcelFileDescriptor.open(resolve(documentId),ParcelFileDescriptor.parseMode(mode));}
    private File child(String parent,String name) throws FileNotFoundException {if(name.isEmpty()||name.equals(".")||name.equals("..")||name.contains("/")||name.contains("\\"))throw new FileNotFoundException("Invalid name");File dir=resolve(parent);File file=new File(dir,name);if(file.exists())throw new FileNotFoundException("Already exists");return file;}
    @Override public String createDocument(String parentId,String mime,String name) throws FileNotFoundException {File f=child(parentId,name);try{boolean ok=DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)?f.mkdir():f.createNewFile();if(!ok)throw new FileNotFoundException();return id(f, volumeId(parentId));}catch(IOException e){throw new FileNotFoundException();}}
    @Override public String renameDocument(String documentId,String name) throws FileNotFoundException {if(documentId.indexOf(':')<0)throw new FileNotFoundException();String volume=volumeId(documentId);File f=resolve(documentId);File dest=child(id(f.getParentFile(),volume),name);if(!f.renameTo(dest))throw new FileNotFoundException();return id(dest, volume);}
    @Override
    public String moveDocument(String documentId, String sourceParentId, String targetParentId)
            throws FileNotFoundException {
        if (documentId.indexOf(':') < 0 || !volumeId(sourceParentId).equals(volumeId(targetParentId))) {
            throw new FileNotFoundException("Unsupported move across storage volumes");
        }
        File original = resolve(documentId);
        File sourceParent = resolve(sourceParentId);
        File targetParent = resolve(targetParentId);
        if (!sourceParent.equals(original.getParentFile()) || !targetParent.isDirectory()
                || targetParent.equals(original)
                || targetParent.getPath().startsWith(original.getPath() + File.separator)) {
            throw new FileNotFoundException("Invalid move destination");
        }
        File target = child(targetParentId, original.getName());
        String targetId = id(target, volumeId(targetParentId));
        try {
            java.nio.file.Files.move(original.toPath(), target.toPath());
            return targetId;
        } catch (IOException failure) {
            throw new FileNotFoundException("Unable to move document");
        }
    }
    @Override public void deleteDocument(String documentId) throws FileNotFoundException {if(documentId.indexOf(':')<0)throw new FileNotFoundException();File f=resolve(documentId);if(!f.delete())throw new FileNotFoundException("Cannot delete document or non-empty folder");}
}





