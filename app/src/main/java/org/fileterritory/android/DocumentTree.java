package org.fileterritory.android;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Builds a bounded metadata snapshot before creating any destination files. */
final class DocumentTree {
    static final int MAX_ENTRIES = 20_000;
    private static final int MAX_DEPTH = 64;

    record Node(Uri uri, String name, String mime, long modified, boolean directory) {}
    record Item(Node node, int parent) {}

    static List<Item> snapshot(ContentResolver resolver, List<Node> selected, BooleanSupplier cancelled)
            throws IOException {
        ArrayList<Item> items = new ArrayList<>();
        HashSet<String> visited = new HashSet<>();
        if (selected.size() > MAX_ENTRIES) throw new IOException("Folder tree limit");
        int[] discovered = {selected.size()};
        for (Node node : selected) append(resolver, node, -1, 0, items, visited, discovered, cancelled);
        return items;
    }

    private static void append(ContentResolver resolver, Node node, int parent, int depth,
            ArrayList<Item> items, HashSet<String> visited, int[] discovered, BooleanSupplier cancelled) throws IOException {
        checkCancelled(cancelled);
        if (depth > MAX_DEPTH || items.size() >= MAX_ENTRIES) throw new IOException("Folder tree limit");
        if (!ZipWriter.validName(node.name())) throw new IOException("Invalid document name");
        String id = DocumentsContract.getDocumentId(node.uri());
        if (!visited.add(node.uri().getAuthority() + "\0" + id)) throw new IOException("Repeated document");
        int index = items.size();
        items.add(new Item(node, parent));
        if (!node.directory()) return;

        String[] columns = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        };
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(node.uri(), id);
        ArrayList<Node> snapshot = new ArrayList<>();
        try (Cursor cursor = resolver.query(children, columns, null, null, null)) {
            if (cursor == null) throw new IOException("Cannot open source folder");
            while (cursor.moveToNext()) {
                checkCancelled(cancelled);
                if (++discovered[0] > MAX_ENTRIES) throw new IOException("Folder tree limit");
                String childId = cursor.getString(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                if (childId == null || name == null || mime == null) throw new IOException("Missing metadata");
                Uri uri = DocumentsContract.buildDocumentUriUsingTree(node.uri(), childId);
                snapshot.add(new Node(uri, name, mime, cursor.isNull(3) ? 0 : cursor.getLong(3),
                        DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)));
            }
        }
        for (Node child : snapshot) append(resolver, child, index, depth + 1, items, visited, discovered, cancelled);
    }

    static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
    }

    private DocumentTree() {}
}

