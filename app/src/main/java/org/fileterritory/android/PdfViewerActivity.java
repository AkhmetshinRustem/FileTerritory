package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Spinner;
import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class PdfViewerActivity extends Activity {
    private static final int SAVE_DOCX = 68;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private PdfRenderer renderer;
    private PdfPageView page;
    private TextView status;
    private Button previous, next, counter, zoomOut, zoomIn, rotate, export, edit;
    private int pages, index;
    private int pageWidth, pageHeight;
    private boolean busy;
    private record Conversion(PdfOcr.Language language, boolean fullOcr) {}
    private Conversion pending;
    private AtomicBoolean stopConversion;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        var uri = getIntent().getData();
        if (uri == null) { finish(); return; }
        var stage = new MediaStage(this, getWindow(), this::finish);
        stage.title.setText(getIntent().getStringExtra("name"));
        export = stage.control("↓", R.string.pdf_to_docx, this::chooseOcr);
        stage.header.addView(export);
        edit = stage.control("rename", R.string.pdf_edit, () -> startActivity(new Intent(this, PdfEditorActivity.class)
                .setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra("name", getIntent().getStringExtra("name")).putExtra("page", index)));
        stage.header.addView(edit);
        stage.header.addView(stage.control("info", R.string.properties, () -> ItemProperties.showFile(this, uri,
                getIntent().getStringExtra("name"), info -> {
                    if (pages > 0) info.add(R.string.property_page_count,
                            java.text.NumberFormat.getIntegerInstance().format(pages));
                    if (pageWidth > 0 && pageHeight > 0) {
                        info.add(R.string.property_current_page, getString(R.string.pdf_page, index + 1, pages));
                        info.add(R.string.property_dimensions, getString(R.string.property_pdf_points, pageWidth, pageHeight));
                    }
                })));
        previous = stage.control("‹", R.string.pdf_previous, () -> showPage(index - 1));
        next = stage.control("›", R.string.pdf_next, () -> showPage(index + 1));
        counter = UiControls.text(this, "", Color.WHITE, Color.TRANSPARENT, Color.WHITE, this::jump);
        zoomOut = stage.control("−", R.string.zoom_out, () -> page.zoomBy(1 / 1.5f));
        zoomIn = stage.control("+", R.string.zoom_in, () -> page.zoomBy(1.5f));
        rotate = stage.control("↻", R.string.pdf_rotate, () -> page.rotatePage());
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        controls.addView(zoomOut);
        controls.addView(previous);
        controls.addView(counter, new LinearLayout.LayoutParams(0, -2, 1));
        controls.addView(next);
        controls.addView(zoomIn);
        controls.addView(rotate);
        stage.footer.addView(controls);
        page = new PdfPageView(this, direction -> showPage(index + direction));
        page.setOnClickListener(view -> stage.toggleControls());
        page.setFocusable(true);
        page.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo node) {
                super.onInitializeAccessibilityNodeInfo(view, node);
                page.addPanActions(node);
                node.setScrollable(pages > 1);
                if (!busy && index > 0) node.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, getString(R.string.pdf_previous)));
                if (!busy && index + 1 < pages) node.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, getString(R.string.pdf_next)));
            }

            @Override public boolean performAccessibilityAction(View view, int action, Bundle arguments) {
                if (!busy && action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD && index > 0) {
                    showPage(index - 1);
                    return true;
                }
                if (!busy && action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && index + 1 < pages) {
                    showPage(index + 1);
                    return true;
                }
                return page.pan(action) || super.performAccessibilityAction(view, action, arguments);
            }
        });
        stage.content.addView(page, new FrameLayout.LayoutParams(-1, -1));
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText(R.string.loading);
        stage.content.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        setContentView(stage);
        updateControls();
        int requested = state == null ? getIntent().getIntExtra("page", 0) : state.getInt("page");
        if (state != null && state.getString("ocr_language") != null) {
            pending = new Conversion(PdfOcr.Language.valueOf(state.getString("ocr_language")), state.getBoolean("full_ocr"));
        }
        worker.execute(() -> {
            try {
                ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(uri, "r");
                if (descriptor == null) throw new IOException("PDF source unavailable");
                try {
                    renderer = new PdfRenderer(descriptor);
                } catch (IOException | RuntimeException failure) {
                    descriptor.close();
                    throw failure;
                }
                int count = renderer.getPageCount();
                if (count < 1) throw new IOException("Empty PDF");
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    pages = count;
                    showPage(Math.max(0, Math.min(requested, pages - 1)));
                });
            } catch (IOException | RuntimeException failure) {
                runOnUiThread(this::showError);
            }
        });
    }

    private void showPage(int requested) {
        if (busy || requested < 0 || requested >= pages) return;
        busy = true;
        updateControls();
        worker.execute(() -> {
            Bitmap rendered = null;
            int pointsWide = 0;
            int pointsHigh = 0;
            try (PdfRenderer.Page source = renderer.openPage(requested)) {
                pointsWide = source.getWidth();
                pointsHigh = source.getHeight();
                float scale = Math.min(4, 2560f / Math.max(source.getWidth(), source.getHeight()));
                int width = Math.max(1, Math.round(source.getWidth() * scale));
                int height = Math.max(1, Math.round(source.getHeight() * scale));
                rendered = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                rendered.eraseColor(Color.WHITE);
                source.render(rendered, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            } catch (RuntimeException failure) {
                if (rendered != null) rendered.recycle();
                rendered = null;
            }
            Bitmap result = rendered;
            int resultWidth = pointsWide;
            int resultHeight = pointsHigh;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    if (result != null) result.recycle();
                    return;
                }
                busy = false;
                if (result == null) {
                    showError();
                } else {
                    index = requested;
                    pageWidth = resultWidth;
                    pageHeight = resultHeight;
                    page.show(result);
                    page.setContentDescription(getString(R.string.pdf_page, index + 1, pages));
                    status.setVisibility(View.GONE);
                }
                updateControls();
            });
        });
    }

    private void showError() {
        if (isFinishing() || isDestroyed()) return;
        status.setText(R.string.pdf_error);
        status.setVisibility(View.VISIBLE);
    }

    private void updateControls() {
        previous.setEnabled(!busy && index > 0);
        next.setEnabled(!busy && index + 1 < pages);
        boolean enabled = pages > 0 && !busy;
        counter.setEnabled(enabled);
        zoomIn.setEnabled(enabled);
        zoomOut.setEnabled(enabled);
        rotate.setEnabled(enabled);
        export.setEnabled(enabled);
        edit.setEnabled(enabled);
        if (pages > 0) {
            counter.setText(getString(R.string.pdf_counter, index + 1, pages));
            UiControls.describe(counter, getString(R.string.pdf_page, index + 1, pages));
        }
    }

    private void jump() {
        var number = new EditText(this);
        number.setInputType(InputType.TYPE_CLASS_NUMBER);
        number.setSingleLine(true);
        number.setSelectAllOnFocus(true);
        number.setText(Integer.toString(index + 1));
        var dialog = new CaptureProtection.DialogBuilder(this).setTitle(R.string.pdf_jump)
                .setMessage(getString(R.string.pdf_page_range, pages)).setView(number)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int selected;
            try { selected = Integer.parseInt(number.getText().toString()); }
            catch (NumberFormatException invalid) { selected = 0; }
            if (selected < 1 || selected > pages) { number.setError(getString(R.string.pdf_page_range, pages)); return; }
            dialog.dismiss();
            showPage(selected - 1);
        });
    }

    private void chooseOcr() {
        if (busy || pending != null || pages == 0) return;
        if (pages > PdfOcr.PAGE_LIMIT) {
            new CaptureProtection.DialogBuilder(this).setMessage(getString(R.string.pdf_ocr_limit, PdfOcr.PAGE_LIMIT))
                    .setPositiveButton(R.string.ok, null).show();
            return;
        }
        var form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int inset = UiControls.dp(this, 20);
        form.setPadding(inset, inset, inset, 0);
        var label = new TextView(this);
        label.setText(R.string.pdf_ocr_language);
        form.addView(label);
        var language = new Spinner(this);
        PdfOcr.Language[] choices = PdfOcr.Language.values();
        String[] names = java.util.Arrays.stream(choices).map(item -> item.label).toArray(String[]::new);
        var adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        language.setAdapter(adapter);
        language.setContentDescription(getString(R.string.pdf_ocr_language));
        language.setSelection(switch (getResources().getConfiguration().getLocales().get(0).getLanguage()) {
            case "ru" -> 1;
            default -> 0;
        });
        form.addView(language);
        var all = new CheckBox(this);
        all.setText(R.string.pdf_ocr_all_pages);
        all.setChecked(android.os.Build.VERSION.SDK_INT < 35);
        if (android.os.Build.VERSION.SDK_INT >= 35) form.addView(all);
        var note = new TextView(this);
        note.setText(R.string.pdf_ocr_layout_note);
        form.addView(note);
        new CaptureProtection.DialogBuilder(this).setTitle(R.string.pdf_to_docx).setView(form)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, (dialog, action) -> {
                    pending = new Conversion(choices[language.getSelectedItemPosition()], all.isChecked());
                    String name = getIntent().getStringExtra("name");
                    if (name != null && name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) name = name.substring(0, name.length() - 4);
                    if (!ZipWriter.validName(name)) name = "PDF";
                    Intent file = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType(DocxWriter.MIME).putExtra(Intent.EXTRA_TITLE, name + ".docx");
                    try { startActivityForResult(file, SAVE_DOCX); }
                    catch (RuntimeException failure) { pending = null; conversionResult(R.string.pdf_ocr_error); }
                }).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SAVE_DOCX) return;
        Conversion settings = pending;
        pending = null;
        if (settings == null || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri source = getIntent().getData();
        Uri target = data.getData();
        if (source.equals(target) || (DocumentsContract.isDocumentUri(this, source) && DocumentsContract.isDocumentUri(this, target)
                && java.util.Objects.equals(source.getAuthority(), target.getAuthority())
                && DocumentsContract.getDocumentId(source).equals(DocumentsContract.getDocumentId(target)))) {
            conversionResult(R.string.pdf_ocr_error);
            return;
        }
        convert(target, settings);
    }

    private void convert(Uri target, Conversion settings) {
        AtomicBoolean cancelled = new AtomicBoolean();
        stopConversion = cancelled;
        busy = true;
        updateControls();
        var progress = new ConversionProgress(this, R.string.pdf_to_docx, getIntent().getStringExtra("name"), "DOCX", cancelled);
        worker.execute(() -> {
            int message = R.string.pdf_ocr_saved;
            try (var output = RemoteDocumentsProvider.openOutput(getContentResolver(), target, "wt")) {
                if (output == null || renderer == null) throw new IOException("Could not open conversion source or destination");
                int count = renderer.getPageCount();
                PdfOcr.convert(this, getIntent().getData(), renderer, output,
                        new PdfOcr.Settings(settings.language(), settings.fullOcr(), PdfOcr.DOCX_DPI, PdfOcr.ScanMode.AUTO), cancelled::get,
                        finished -> runOnUiThread(() -> {
                            if (!cancelled.get()) {
                                progress.update(new FileConverter.Progress(R.string.conversion_recognizing, finished, count, 0));
                            }
                        }));
            } catch (IOException | RuntimeException | LinkageError failure) {
                message = cancelled.get() ? R.string.pdf_ocr_cancelled
                        : failure instanceof PdfOcr.NoText ? R.string.pdf_ocr_no_text : R.string.pdf_ocr_error;
                try {
                    if (!DocumentsContract.deleteDocument(getContentResolver(), target)) message = R.string.pdf_ocr_partial;
                } catch (Exception cleanup) { message = R.string.pdf_ocr_partial; }
            }
            int outcome = message;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                progress.dismiss();
                stopConversion = null;
                busy = false;
                updateControls();
                if (outcome == R.string.pdf_ocr_saved) ConverterActivity.resultActions(this, target, ConversionFormats.Format.DOCX, outcome);
                else conversionResult(outcome);
            });
        });
    }

    private void conversionResult(int message) {
        new CaptureProtection.DialogBuilder(this).setMessage(message).setPositiveButton(R.string.ok, null).show();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("page", index);
        if (pending != null) {
            state.putString("ocr_language", pending.language().name());
            state.putBoolean("full_ocr", pending.fullOcr());
        }
    }

    @Override protected void onDestroy() {
        if (stopConversion != null) stopConversion.set(true);
        worker.execute(() -> {
            if (renderer != null) renderer.close();
        });
        worker.shutdown();
        super.onDestroy();
    }
}
