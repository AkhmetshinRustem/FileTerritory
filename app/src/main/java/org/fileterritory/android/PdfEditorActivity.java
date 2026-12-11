package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

public final class PdfEditorActivity extends Activity {
    private static final int ADD = 74, SAVE = 75;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayList<Uri> sources = new ArrayList<>();
    private final ArrayList<String> names = new ArrayList<>();
    private final ArrayList<PdfPageEdits.Page> order = new ArrayList<>();
    private Appearance.Palette palette;
    private ListView list;
    private ArrayAdapter<PdfPageEdits.Page> adapter;
    private ImageView preview;
    private Bitmap thumbnail;
    private int generation, selected;
    private TextView details;
    private Button add, save, move, left, right, delete, blank;
    private boolean busy, changed;
    private volatile boolean stopped;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri source = getIntent().getData();
        if (source == null) { finish(); return; }
        palette = Appearance.palette(this);
        var root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Appearance.backdrop(root, palette, Appearance.effects(this));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        var toolbar = row();
        toolbar.setBackgroundColor(palette.panel());
        toolbar.addView(icon("‹", R.string.close, this::closeEditor));
        var title = label(getString(R.string.pdf_edit), 19, palette.foreground());
        title.setAccessibilityHeading(true);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        toolbar.addView(icon("info", R.string.properties, this::showProperties));
        save = icon("save", R.string.pdf_save_copy, this::chooseOutput);
        toolbar.addView(save);
        root.addView(toolbar);

        var layout = UiControls.column(this, 700);
        layout.setOrientation(LinearLayout.VERTICAL);
        int margin = UiControls.dp(this, 12);
        layout.setPadding(margin, margin, margin, margin);
        var info = row();
        info.setBackground(UiControls.background(this, palette.panel(), palette.accent()));
        preview = new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        var previewSize = new LinearLayout.LayoutParams(UiControls.dp(this, 82), UiControls.dp(this, 106));
        previewSize.setMargins(margin, margin, margin, margin);
        info.addView(preview, previewSize);
        details = label("", 15, palette.foreground());
        details.setMaxLines(4);
        details.setEllipsize(TextUtils.TruncateAt.END);
        details.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        info.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
        layout.addView(info);

        var files = row();
        add = button(R.string.pdf_add_documents, this::pick);
        blank = icon("+", R.string.pdf_blank_page, this::insertBlank);
        files.addView(add, new LinearLayout.LayoutParams(0, -2, 1));
        files.addView(blank);
        var commands = row();
        move = icon("⇅", R.string.pdf_move_page, this::movePage);
        left = icon("↶", R.string.pdf_rotate_left, () -> rotate(-90));
        right = icon("↷", R.string.pdf_rotate_right, () -> rotate(90));
        delete = icon("delete", R.string.pdf_delete_page, this::delete);
        for (var command : List.of(move, left, right, delete)) commands.addView(command, new LinearLayout.LayoutParams(0, -2, 1));
        layout.addView(files);
        layout.addView(commands);

        list = new ListView(this);
        list.setItemsCanFocus(false);
        list.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(UiControls.dp(this, 4));
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, order) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                var item = convertView instanceof TextView text ? text : label("", 15, palette.foreground());
                item.setText(rowLabel(position));
                item.setTextColor(position == selected ? palette.accent() : palette.foreground());
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.setPadding(UiControls.dp(PdfEditorActivity.this, 14), 0, UiControls.dp(PdfEditorActivity.this, 12), 0);
                item.setMinHeight(UiControls.dp(PdfEditorActivity.this, 48));
                item.setSingleLine();
                item.setEllipsize(TextUtils.TruncateAt.END);
                item.setBackground(UiControls.background(PdfEditorActivity.this, position == selected ? palette.tile() : palette.panel(), palette.accent()));
                item.setSelected(position == selected);
                return item;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, child, position, id) -> select(position));
        layout.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        var body = new android.widget.FrameLayout(this);
        body.addView(layout, new android.widget.FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        root.requestApplyInsets();
        if (state != null && restore(state)) refresh();
        else load(List.of(source), true);
    }

    private void showProperties() {
        if (order.isEmpty()) return;
        int index = Math.max(0, Math.min(selected, order.size() - 1));
        var current = order.get(index);
        int count = order.size();
        int position = index + 1;
        String title = current.source() < 0 ? getString(R.string.pdf_blank_page) : names.get(current.source());
        Uri uri = current.source() < 0 ? null : sources.get(current.source());
        ItemProperties.showFile(this, uri, title, info -> {
            info.add(R.string.property_page_count, java.text.NumberFormat.getIntegerInstance().format(count));
            info.add(R.string.property_current_page, getString(R.string.pdf_page, position, count));
            if (current.source() >= 0) info.add(R.string.property_source, sourceLabel(current));
        });
    }

    private LinearLayout row() {
        var row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private TextView label(String text, int size, int color) {
        var view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private Button button(int title, Runnable action) {
        return UiControls.text(this, getString(title), palette.foreground(), palette.tile(), palette.accent(), action);
    }

    private Button icon(String glyph, int title, Runnable action) {
        return UiControls.icon(this, glyph, title, palette.accent(), Color.TRANSPARENT, action);
    }

    private String sourceLabel(PdfPageEdits.Page page) {
        if (page.source() < 0) return getString(R.string.pdf_blank_page);
        return getString(R.string.pdf_page_source, names.get(page.source()), page.index() + 1);
    }

    private String rowLabel(int position) {
        var page = order.get(position);
        String label = (position + 1) + "   " + sourceLabel(page);
        return page.rotation() == 0 ? label : label + "   ·   " + page.rotation() + "°";
    }

    private void controls() {
        boolean ready = !busy && !order.isEmpty();
        add.setEnabled(ready);
        blank.setEnabled(ready && order.size() < PdfPageEdits.LIMIT);
        save.setEnabled(ready);
        move.setEnabled(ready && order.size() > 1);
        left.setEnabled(ready);
        right.setEnabled(ready);
        delete.setEnabled(ready && order.size() > 1);
        list.setEnabled(ready);
    }

    private void select(int position) {
        selected = position;
        refresh();
    }

    private void refresh() {
        adapter.notifyDataSetChanged();
        controls();
        if (order.isEmpty()) return;
        var page = order.get(selected);
        details.setText(getString(R.string.pdf_page, selected + 1, order.size()) + "\n" + sourceLabel(page));
        showPreview(page);
    }

    private void showPreview(PdfPageEdits.Page page) {
        int request = ++generation;
        replacePreview(null);
        if (page.source() < 0) {
            Bitmap empty = Bitmap.createBitmap(84, 119, Bitmap.Config.ARGB_8888);
            empty.eraseColor(Color.WHITE);
            replacePreview(rotated(empty, page.rotation()));
            return;
        }
        Uri uri = sources.get(page.source());
        worker.execute(() -> {
            Bitmap result = null;
            try (var renderer = open(uri); var source = renderer.openPage(page.index())) {
                float factor = 240f / Math.max(source.getWidth(), source.getHeight());
                result = Bitmap.createBitmap(Math.max(1, Math.round(source.getWidth() * factor)),
                        Math.max(1, Math.round(source.getHeight() * factor)), Bitmap.Config.ARGB_8888);
                result.eraseColor(Color.WHITE);
                source.render(result, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                result = rotated(result, page.rotation());
            } catch (IOException | RuntimeException ignored) {
                if (result != null) result.recycle();
                result = null;
            }
            Bitmap bitmap = result;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed() && request == generation) replacePreview(bitmap);
                else if (bitmap != null) bitmap.recycle();
            });
        });
    }

    private static Bitmap rotated(Bitmap bitmap, int degrees) {
        if (degrees == 0) return bitmap;
        var matrix = new Matrix();
        matrix.setRotate(degrees);
        Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
        if (rotated != bitmap) bitmap.recycle();
        return rotated;
    }

    private void replacePreview(Bitmap replacement) {
        preview.setImageBitmap(replacement);
        if (thumbnail != null) thumbnail.recycle();
        thumbnail = replacement;
    }

    private PdfRenderer open(Uri uri) throws IOException {
        var descriptor = getContentResolver().openFileDescriptor(uri, "r");
        if (descriptor == null) throw new IOException("No PDF source");
        try { return new PdfRenderer(descriptor); }
        catch (IOException | RuntimeException failure) { descriptor.close(); throw failure; }
    }

    private void load(List<Uri> files, boolean first) {
        busy = true;
        controls();
        details.setText(R.string.loading);
        int existing = order.size();
        worker.execute(() -> {
            var importedNames = new ArrayList<String>();
            var counts = new ArrayList<Integer>();
            int count = existing;
            boolean success = true;
            try {
                for (var uri : files) {
                    if (stopped) return;
                    try (var renderer = open(uri)) {
                        int pages = renderer.getPageCount();
                        if (pages < 1 || pages > PdfPageEdits.LIMIT - count) throw new IOException("PDF page limit");
                        count += pages;
                        counts.add(pages);
                    }
                    importedNames.add(first ? name(uri, getIntent().getStringExtra("name")) : name(uri, null));
                }
            } catch (IOException | RuntimeException failure) { success = false; }
            boolean loaded = success;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                busy = false;
                if (loaded) {
                    for (int i = 0; i < files.size(); i++) {
                        int source = sources.size();
                        sources.add(files.get(i));
                        names.add(importedNames.get(i));
                        for (int p = 0; p < counts.get(i); p++) order.add(new PdfPageEdits.Page(source, p, 0));
                    }
                    changed |= !first;
                    int requested = first ? getIntent().getIntExtra("page", 0) : existing;
                    select(Math.max(0, Math.min(requested, order.size() - 1)));
                    list.setSelection(selected);
                } else {
                    refresh();
                    if (order.isEmpty()) details.setText(R.string.pdf_edit_error);
                    message(R.string.pdf_edit_error);
                }
            });
        });
    }

    private String name(Uri uri, String hint) {
        if (hint != null && !hint.isBlank()) return hint;
        try (var cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) return cursor.getString(0);
        } catch (RuntimeException ignored) {}
        return "PDF";
    }

    private void pick() {
        var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/pdf")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(intent, ADD); }
        catch (RuntimeException failure) { message(R.string.pdf_edit_error); }
    }

    private void insertBlank() {
        order.add(++selected, new PdfPageEdits.Page(-1, 0, 0));
        changed = true;
        refresh();
        list.setSelection(selected);
    }

    private void rotate(int degrees) {
        order.set(selected, order.get(selected).rotate(degrees));
        changed = true;
        refresh();
    }

    private void delete() {
        new CaptureProtection.DialogBuilder(this).setMessage(getString(R.string.pdf_delete_prompt, selected + 1))
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.pdf_delete_page, (dialog, which) -> {
                    order.remove(selected);
                    selected = Math.min(selected, order.size() - 1);
                    changed = true;
                    refresh();
                }).show();
    }

    private void movePage() {
        var position = new EditText(this);
        position.setInputType(InputType.TYPE_CLASS_NUMBER);
        position.setSingleLine(true);
        position.setSelectAllOnFocus(true);
        position.setText(Integer.toString(selected + 1));
        var dialog = new CaptureProtection.DialogBuilder(this).setTitle(R.string.pdf_move_page)
                .setMessage(getString(R.string.pdf_page_range, order.size())).setView(position)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int target;
            try { target = Integer.parseInt(position.getText().toString()); }
            catch (NumberFormatException invalid) { target = 0; }
            if (target < 1 || target > order.size()) { position.setError(getString(R.string.pdf_page_range, order.size())); return; }
            if (target - 1 != selected) {
                order.add(target - 1, order.remove(selected));
                changed = true;
                select(target - 1);
                list.setSelection(selected);
            }
            dialog.dismiss();
        });
    }

    private void chooseOutput() {
        String base = names.get(0).replaceFirst("(?i)\\.pdf$", "");
        var intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/pdf")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, base + "-edited.pdf");
        try { startActivityForResult(intent, SAVE); }
        catch (RuntimeException failure) { message(R.string.pdf_edit_error); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        if (request == ADD) {
            var files = new ArrayList<Uri>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    Uri uri = data.getClipData().getItemAt(i).getUri();
                    if (uri != null) files.add(uri);
                }
            } else if (data.getData() != null) files.add(data.getData());
            if (!files.isEmpty()) load(files, false);
        } else if (request == SAVE && data.getData() != null && !order.isEmpty()) save(data.getData());
    }

    private void save(Uri target) {
        for (var source : sources) {
            if (source.equals(target) || java.util.Objects.equals(source.getAuthority(), target.getAuthority())
                    && DocumentsContract.isDocumentUri(this, source) && DocumentsContract.isDocumentUri(this, target)
                    && DocumentsContract.getDocumentId(source).equals(DocumentsContract.getDocumentId(target))) {
                message(R.string.pdf_edit_error);
                return;
            }
        }
        busy = true;
        controls();
        var progress = new ConversionProgress(this, R.string.pdf_saving, names.get(0), "PDF", null);
        var edits = List.copyOf(order);
        var originals = List.copyOf(sources);
        worker.execute(() -> {
            int status = R.string.pdf_edit_saved;
            try {
                PDFBoxResourceLoader.init(getApplicationContext());
                if (originals.stream().anyMatch(ContainerDocumentProvider::isContainer)) {
                    try (var output = RemoteDocumentsProvider.openOutput(getContentResolver(), target, "wt")) {
                        if (output == null) throw new IOException("No PDF destination");
                        PdfPageEdits.saveInMemory(output, originals.size(), edits,
                                index -> getContentResolver().openInputStream(originals.get(index)), () -> stopped);
                    }
                } else {
                    var cache = getCacheDir();
                    var temporary = Files.createTempFile(cache.toPath(), "pdf-edit-", ".pdf");
                    try {
                        PdfPageEdits.save(cache, temporary.toFile(), originals.size(), edits,
                                index -> getContentResolver().openInputStream(originals.get(index)), () -> stopped);
                        if (stopped) throw new IOException("PDF save stopped");
                        try (var descriptor = android.os.ParcelFileDescriptor.open(temporary.toFile(), android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                             var check = new PdfRenderer(descriptor)) {
                            if (check.getPageCount() != edits.size()) throw new IOException("Invalid PDF output");
                        }
                        try (var output = RemoteDocumentsProvider.openOutput(getContentResolver(), target, "wt")) {
                            if (output == null) throw new IOException("No PDF destination");
                            Files.copy(temporary, output);
                        }
                    } finally { Files.deleteIfExists(temporary); }
                }
            } catch (IOException | RuntimeException | LinkageError failure) {
                status = R.string.pdf_edit_error;
                try { if (!DocumentsContract.deleteDocument(getContentResolver(), target)) status = R.string.pdf_ocr_partial; }
                catch (Exception ignored) { status = R.string.pdf_ocr_partial; }
            }
            int outcome = status;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                progress.dismiss();
                busy = false;
                if (outcome == R.string.pdf_edit_saved) changed = false;
                controls();
                if (outcome == R.string.pdf_edit_saved) {
                    new CaptureProtection.DialogBuilder(this).setMessage(outcome).setNegativeButton(R.string.close, null)
                            .setPositiveButton(R.string.pdf_open_saved, (dialog, which) -> startActivity(
                                    new Intent(this, PdfViewerActivity.class).setData(target)
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra("name", name(target, null)))).show();
                } else message(outcome);
            });
        });
    }

    private void message(int text) {
        new CaptureProtection.DialogBuilder(this).setMessage(text).setPositiveButton(R.string.ok, null).show();
    }

    private void closeEditor() {
        if (busy) return;
        if (!changed) finish();
        else new CaptureProtection.DialogBuilder(this).setMessage(R.string.pdf_discard_edits).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.close, (dialog, which) -> finish()).show();
    }

    @Override public void onBackPressed() { closeEditor(); }

    private boolean restore(Bundle state) {
        var uris = state.getParcelableArrayList("uris", Uri.class);
        var restoredNames = state.getStringArrayList("names");
        int[] pages = state.getIntArray("pages");
        if (uris == null || restoredNames == null || pages == null || pages.length == 0) return false;
        sources.addAll(uris);
        names.addAll(restoredNames);
        for (int i = 0; i < pages.length; i += 3) order.add(new PdfPageEdits.Page(pages[i], pages[i + 1], pages[i + 2]));
        selected = state.getInt("selected");
        changed = state.getBoolean("changed");
        return true;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelableArrayList("uris", sources);
        state.putStringArrayList("names", names);
        int[] pages = new int[order.size() * 3];
        for (int i = 0; i < order.size(); i++) {
            var page = order.get(i);
            pages[i * 3] = page.source();
            pages[i * 3 + 1] = page.index();
            pages[i * 3 + 2] = page.rotation();
        }
        state.putIntArray("pages", pages);
        state.putInt("selected", selected);
        state.putBoolean("changed", changed);
    }

    @Override protected void onDestroy() {
        stopped = true;
        replacePreview(null);
        worker.shutdown();
        super.onDestroy();
    }
}
