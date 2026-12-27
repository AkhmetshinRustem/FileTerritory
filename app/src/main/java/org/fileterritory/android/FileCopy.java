package org.fileterritory.android;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/** Copies through the document provider without staging content or replacing existing items. */
final class FileCopy {
    static void copy(ContentResolver resolver, DocumentTree.Node source, Uri destination,
            BooleanSupplier cancelled, LongConsumer progress) throws IOException {
        copy(resolver, source, destination, false, null, cancelled, progress);
    }

    static void copyKeepingBoth(ContentResolver resolver, DocumentTree.Node source, Uri destination,
            BooleanSupplier cancelled, LongConsumer progress) throws IOException {
        copy(resolver, source, destination, true, null, cancelled, progress);
    }

    static void duplicate(ContentResolver resolver, DocumentTree.Node source, Uri parent,
            BooleanSupplier cancelled, LongConsumer progress) throws IOException {
        copy(resolver, source, parent, true, null, cancelled, progress);
    }

    static void moveAcross(ContentResolver resolver, DocumentTree.Node source, Uri destination, boolean keepBoth,
            BooleanSupplier cancelled, LongConsumer progress) throws IOException {
        var hashes = new java.util.HashMap<Uri, byte[]>();
        var snapshot = copy(resolver, source, destination, keepBoth, hashes, cancelled, progress);
        DocumentTree.checkCancelled(cancelled);
        if (!snapshot.equals(DocumentTree.snapshot(resolver, List.of(source), cancelled))) {
            throw new IOException("Source changed during transfer");
        }
        // Reopen every original. Providers may return stale or missing modification dates.
        byte[] buffer = new byte[65536];
        try {
            for (var item : snapshot) {
                var node = item.node();
                if (node.directory()) continue;
                var actual = digest();
                try (var input = RemoteDocumentsProvider.openTransferInput(resolver, node.uri(), null)) {
                    if (input == null) throw new IOException("Cannot recheck source");
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        DocumentTree.checkCancelled(cancelled);
                        actual.update(buffer, 0, count);
                    }
                }
                if (!MessageDigest.isEqual(actual.digest(), hashes.get(node.uri()))) {
                    throw new IOException("Source changed during transfer");
                }
            }
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
        DocumentTree.checkCancelled(cancelled);
        // Complete source cleanup without accepting cancellation between deletions.
        for (int i = snapshot.size() - 1; i >= 0; i--) {
            var node = snapshot.get(i).node();
            if ((node.directory() && !isEmpty(resolver, node.uri()))
                    || !DocumentsContract.deleteDocument(resolver, node.uri())) {
                throw new IOException("Verified destination retained; source cleanup incomplete");
            }
        }
    }

    private static List<DocumentTree.Item> copy(ContentResolver resolver, DocumentTree.Node source, Uri destination,
            boolean duplicate, java.util.Map<Uri, byte[]> hashes,
            BooleanSupplier cancelled, LongConsumer progress) throws IOException {
        DocumentTree.checkCancelled(cancelled);
        boolean sameProvider = Objects.equals(source.uri().getAuthority(), destination.getAuthority());
        if (source.directory() && sameProvider
                && (DocumentsContract.getDocumentId(source.uri()).equals(DocumentsContract.getDocumentId(destination))
                || DocumentsContract.isChildDocument(resolver, source.uri(), destination))) {
            throw new IOException("Folder cannot be copied into itself");
        }
        List<DocumentTree.Item> items = DocumentTree.snapshot(resolver, List.of(source), cancelled);
        var existing = inspectDestination(resolver, destination, cancelled);
        String rootName = duplicate && existing.names().contains(source.name())
                ? DuplicateNames.choose(source.name(), source.directory(), existing.names()) : source.name();
        if (!duplicate && existing.names().contains(rootName)) throw new IOException("Name already exists");
        Set<String> protectedIds = existing.ids();
        if (sameProvider) {
            for (var item : items) protectedIds.add(DocumentsContract.getDocumentId(item.node().uri()));
        }
        ArrayList<Uri> written = new ArrayList<>(items.size());
        byte[] buffer = new byte[65536];
        try {
            long transferred = 0;
            for (DocumentTree.Item item : items) {
                DocumentTree.checkCancelled(cancelled);
                DocumentTree.Node node = item.node();
                Uri parent = item.parent() < 0 ? destination : written.get(item.parent());
                String mime = node.directory() ? DocumentsContract.Document.MIME_TYPE_DIR
                        : Objects.toString(node.mime(), "application/octet-stream");
                String name = item.parent() < 0 ? rootName : node.name();
                Uri created = DocumentsContract.createDocument(resolver, parent, mime, name);
                if (created == null) throw new IOException("Cannot create destination");
                String id = DocumentsContract.getDocumentId(created);
                if (!protectedIds.add(id)) throw new IOException("Provider reused an existing document");
                // Keep the URI under the permission tree even when a provider returns a bare document URI.
                created = DocumentsContract.buildDocumentUriUsingTree(destination, id);
                written.add(created);
                if (!node.directory()) {
                    long previous = transferred;
                    transferred += stream(resolver, node.uri(), created, buffer, hashes, cancelled,
                            count -> progress.accept(previous + count));
                }
            }
            DocumentTree.checkCancelled(cancelled);
            return items;
        } catch (Exception failure) {
            for (int i = written.size() - 1; i >= 0; i--) {
                Uri uri = written.get(i);
                try {
                    if (!items.get(i).node().directory() || isEmpty(resolver, uri)) {
                        DocumentsContract.deleteDocument(resolver, uri);
                    }
                } catch (Exception ignored) {
                    // The provider may leave a partial output.
                }
            }
            throw new IOException("Copy failed", failure);
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private static long stream(ContentResolver resolver, Uri source, Uri destination, byte[] buffer, java.util.Map<Uri, byte[]> hashes,
            BooleanSupplier cancelled, LongConsumer progress) throws IOException {
        MessageDigest digest = hashes != null ? digest() : null;
        long size;
        try (InputStream sourceStream = RemoteDocumentsProvider.openTransferInput(resolver, source, destination)) {
            if (sourceStream == null) throw new IOException("Cannot open source stream");
            InputStream input = digest == null ? sourceStream : new DigestInputStream(sourceStream, digest);
            size = write(resolver, input, destination, buffer, cancelled, progress);
        }
        if (digest != null) {
            byte[] expected = digest.digest();
            hashes.put(source, expected);
            try (InputStream target = RemoteDocumentsProvider.openTransferInput(resolver, destination, null)) {
                if (target == null) throw new IOException("Cannot verify destination");
                int count;
                long actual = 0;
                while ((count = target.read(buffer)) != -1) {
                    DocumentTree.checkCancelled(cancelled);
                    actual += count;
                    digest.update(buffer, 0, count);
                }
                if (actual != size || !MessageDigest.isEqual(expected, digest.digest())) {
                    throw new IOException("Destination verification failed");
                }
            }
        }
        return size;
    }

    private static MessageDigest digest() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException unavailable) { throw new IOException(unavailable); }
    }

    private static long write(ContentResolver resolver, InputStream in, Uri destination, byte[] buffer,
            BooleanSupplier cancelled, LongConsumer progress) throws IOException {
        if (RemoteDocumentsProvider.isRemote(destination)) {
            long[] total = {0};
            RemoteDocumentsProvider.write(destination, in, cancelled, count -> {
                total[0] = count;
                progress.accept(count);
            });
            return total[0];
        }
        try (OutputStream out = resolver.openOutputStream(destination, "w")) {
            if (out == null) throw new IOException("Cannot open file stream");
            long transferred = 0;
            int count;
            while (true) {
                DocumentTree.checkCancelled(cancelled);
                count = in.read(buffer);
                if (count < 0) return transferred;
                DocumentTree.checkCancelled(cancelled);
                out.write(buffer, 0, count);
                transferred += count;
                progress.accept(transferred);
            }
        }
    }

    private record Destination(Set<String> names, Set<String> ids) {}

    private static Destination inspectDestination(ContentResolver resolver, Uri directory, BooleanSupplier cancelled)
            throws IOException {
        var names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var ids = new HashSet<String>();
        ids.add(DocumentsContract.getDocumentId(directory));
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(directory, DocumentsContract.getDocumentId(directory));
        String[] columns = {DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID};
        try (Cursor cursor = resolver.query(children, columns,
                null, null, null)) {
            if (cursor == null) throw new IOException("Cannot inspect destination");
            while (cursor.moveToNext()) {
                DocumentTree.checkCancelled(cancelled);
                String name = cursor.getString(0), id = cursor.getString(1);
                if (name != null) names.add(name);
                if (id != null) ids.add(id);
            }
        }
        return new Destination(names, ids);
    }

    private static boolean isEmpty(ContentResolver resolver, Uri dir) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(dir, DocumentsContract.getDocumentId(dir));
        try (Cursor cursor = resolver.query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID},
                null, null, null)) {
            return cursor != null && !cursor.moveToFirst();
        }
    }

    private FileCopy() {}
}
