package org.fileterritory.android;

import com.tom_roush.pdfbox.cos.COSDictionary;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField;
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDNonTerminalField;
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTerminalField;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

final class PdfPageEdits {
    static final int LIMIT = 2_000;
    record Page(int source, int index, int rotation) {
        Page rotate(int degrees) { return new Page(source, index, Math.floorMod(rotation + degrees, 360)); }
    }
    interface Source { InputStream open(int index) throws IOException; }

    static void save(File cache, File file, int sourceCount, List<Page> order, Source input,
            BooleanSupplier cancelled) throws IOException {
        if (order.isEmpty() || order.size() > LIMIT) throw new IOException("Invalid page count");
        var memory = MemoryUsageSetting.setupTempFileOnly().setTempDir(cache);
        try (var output = new PDDocument(memory)) {
            var merged = new PDFMergerUtility();
            var pages = new ArrayList<List<PDPage>>(sourceCount);
            var tree = output.getPages();
            var used = new boolean[sourceCount];
            for (var page : order) if (page.source() >= 0) used[page.source()] = true;
            for (int i = 0; i < sourceCount; i++) {
                check(cancelled);
                if (!used[i]) { pages.add(List.of()); continue; }
                int start = tree.getCount();
                try (var stream = input.open(i)) {
                    if (stream == null) throw new IOException("Could not read source PDF");
                    try (var source = PDDocument.load(stream, memory)) {
                        if (!source.getCurrentAccessPermission().canAssembleDocument()) {
                            throw new IOException("PDF permission forbids assembly");
                        }
                        if (source.getNumberOfPages() > LIMIT) throw new IOException("PDF source page limit");
                        merged.appendDocument(output, source);
                    }
                }
                var added = new ArrayList<PDPage>();
                for (int p = start; p < tree.getCount(); p++) added.add(tree.get(p));
                pages.add(added);
            }
            while (tree.getCount() > 0) tree.remove(tree.getCount() - 1);
            Set<COSDictionary> keptWidgets = Collections.newSetFromMap(new IdentityHashMap<>());
            for (var item : order) {
                check(cancelled);
                var page = item.source() < 0 ? new PDPage(PDRectangle.A4) : pages.get(item.source()).get(item.index());
                page.setRotation(Math.floorMod(page.getRotation() + item.rotation(), 360));
                tree.add(page);
                for (var annotation : page.getAnnotations()) keptWidgets.add(annotation.getCOSObject());
            }
            var form = output.getDocumentCatalog().getAcroForm(null);
            if (form != null) {
                var fields = new ArrayList<>(form.getFields());
                pruneFields(fields, keptWidgets);
                form.setFields(fields);
            }
            check(cancelled);
            output.save(file);
        }
    }

    private static void pruneFields(List<PDField> fields,
            Set<COSDictionary> keptWidgets) {
        fields.removeIf(field -> {
            if (field instanceof PDNonTerminalField group) {
                var children = new ArrayList<>(group.getChildren());
                pruneFields(children, keptWidgets);
                group.setChildren(children);
                return children.isEmpty();
            }
            var widgets = field.getWidgets();
            var retained = widgets.stream()
                    .filter(widget -> keptWidgets.contains(widget.getCOSObject())).toList();
            if (retained.isEmpty()) return true;
            if (retained.size() < widgets.size() && field instanceof PDTerminalField terminal) {
                terminal.setWidgets(retained);
            }
            return false;
        });
    }

    private static void check(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) throw new java.io.InterruptedIOException();
    }

    private PdfPageEdits() {}
}
