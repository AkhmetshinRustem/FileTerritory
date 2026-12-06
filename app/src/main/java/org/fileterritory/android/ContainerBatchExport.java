package org.fileterritory.android;

import android.content.ContentResolver;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

final class ContainerBatchExport {
    record Result(int saved, int failed, boolean cancelled, boolean partial, boolean destinationError, boolean sourceError) {}

    static Result write(ContentResolver resolver, Uri tree, String folderName, ContainerHeader.Session session,
            List<FatRoot.Entry> entries, Predicate<Uri> safeOutput, BooleanSupplier cancelled,
            BiConsumer<Integer, Integer> progress) {
        List<ContainerExportPlan.Item> plan;
        try {
            plan = ContainerExportPlan.collect(entries, session::list, cancelled);
        } catch (IOException | java.security.GeneralSecurityException failure) {
            boolean stopped = cancelled.getAsBoolean() || Thread.currentThread().isInterrupted();
            return new Result(0, 0, stopped, false, false, !stopped);
        }
        int saved = 0, failed = 0;
        boolean partial = false;
        try {
            if (cancelled.getAsBoolean()) return new Result(0, 0, true, false, false, false);
            String parentId = DocumentsContract.getTreeDocumentId(tree);
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId);
            HashSet<String> existing = children(resolver, tree, parentId);
            Uri directory = create(resolver, tree, parent, DocumentsContract.Document.MIME_TYPE_DIR, folderName, existing, safeOutput);
            Uri[] outputs = new Uri[plan.size()];
            progress.accept(0, plan.size());
            for (int i = 0; i < plan.size(); i++) {
                if (cancelled.getAsBoolean()) break;
                ContainerExportPlan.Item item = plan.get(i);
                FatRoot.Entry entry = item.entry();
                Uri itemParent = item.parent() < 0 ? directory : outputs[item.parent()];
                Uri output = null;
                try {
                    if (itemParent == null) throw new IOException("Parent was not created");
                    if (entry.directory()) {
                        outputs[i] = create(resolver, tree, itemParent, DocumentsContract.Document.MIME_TYPE_DIR,
                                entry.name(), existing, safeOutput);
                    } else {
                        String mime = Objects.toString(ContainerPreview.mime(entry.name()), "application/octet-stream");
                        output = create(resolver, tree, itemParent, mime, entry.name(), existing, safeOutput);
                        try (var stream = resolver.openOutputStream(output, "w")) {
                            if (stream == null) throw new IOException("Cannot open export destination");
                            session.copyTo(entry, stream, cancelled);
                        }
                    }
                    saved++;
                } catch (Exception failure) {
                    if (!cancelled.getAsBoolean()) failed++;
                    if (output != null && !delete(resolver, output)) partial = true;
                }
                progress.accept(saved + failed, plan.size());
            }
            if (saved == 0 && !partial) delete(resolver, directory);
            return new Result(saved, failed, cancelled.getAsBoolean(), partial, false, false);
        } catch (Exception failure) {
            return new Result(saved, failed, cancelled.getAsBoolean(), partial, true, false);
        }
    }

    private static HashSet<String> children(ContentResolver resolver, Uri tree, String parentId) throws IOException {
        var ids = new HashSet<String>();
        ids.add(parentId);
        Uri folder = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        try (var rows = resolver.query(folder, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID}, null, null, null)) {
            if (rows == null) throw new IOException("Cannot list export destination");
            while (rows.moveToNext()) ids.add(rows.getString(0));
        }
        return ids;
    }

    private static Uri create(ContentResolver resolver, Uri tree, Uri parent, String mime, String name,
            HashSet<String> ids, Predicate<Uri> safeOutput) throws IOException {
        Uri raw = DocumentsContract.createDocument(resolver, parent, mime, name);
        if (raw == null || !Objects.equals(raw.getAuthority(), tree.getAuthority())) throw new IOException("Invalid document");
        String id = DocumentsContract.getDocumentId(raw);
        Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, id);
        if (ids.contains(id) || !safeOutput.test(doc)) throw new IOException("Existing or unsafe document");
        ids.add(id);
        return doc;
    }

    private static boolean delete(ContentResolver resolver, Uri document) {
        try { return DocumentsContract.deleteDocument(resolver, document); }
        catch (Exception failure) { return false; }
    }

    private ContainerBatchExport() {}
}
