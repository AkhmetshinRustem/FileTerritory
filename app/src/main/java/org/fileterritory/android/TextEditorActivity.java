package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class TextEditorActivity extends Activity {
    private static final int SAVE_COPY = 14;
    private static final int LIMIT = 512 * 1024;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService highlighter = Executors.newSingleThreadExecutor();
    private final Runnable queueSyntax = this::highlight;
    private Uri uri;
    private EditText editor;
    private Button save, syntax;
    private Appearance.Palette palette;
    private CodeSyntax.Mode detected, override, displayed;
    private Future<?> pendingHighlight;
    private byte[] originalHash;
    private boolean loaded, dirty, busy;
    private boolean container;
    private int revision;
    private TextEncoding encoding = TextEncoding.UTF8;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        uri = getIntent().getData();
        if (uri == null) { finish(); return; }
        container = ContainerDocumentProvider.isContainer(uri);
        String name = getIntent().getStringExtra("name");
        detected = CodeSyntax.forFile(name);
        palette = Appearance.palette(this);

        var root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Appearance.backdrop(root, palette, Appearance.effects(this));
        setContentView(root);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        root.requestApplyInsets();

        var toolbar = new LinearLayout(this);
        toolbar.setBackgroundColor(palette.panel());
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        int ink = palette.foreground();
        toolbar.addView(UiControls.icon(this, "←", R.string.back, ink, Color.TRANSPARENT, this::onBackPressed));
        var title = new TextView(this);
        title.setText(name);
        title.setTextColor(ink);
        title.setTextSize(17);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setAccessibilityHeading(true);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        syntax = UiControls.icon(this, "</>", R.string.editor_syntax, ink, Color.TRANSPARENT, this::chooseSyntax);
        toolbar.addView(syntax);
        toolbar.addView(UiControls.icon(this, "Aa", R.string.editor_encoding, ink, Color.TRANSPARENT, this::chooseEncoding));
        toolbar.addView(UiControls.icon(this, "info", R.string.properties, ink, Color.TRANSPARENT,
                () -> ItemProperties.showFile(this, uri, name, info -> {
                    if (loaded) {
                        info.add(R.string.editor_encoding, encoding.label());
                        info.add(R.string.property_preview_length,
                                java.text.NumberFormat.getIntegerInstance().format(Character.codePointCount(editor.getText(), 0, editor.length())));
                    }
                })));
        save = UiControls.icon(this, "save",
                container && !ContainerDocumentProvider.canReplace(uri) ? R.string.container_export : R.string.save,
                ink, Color.TRANSPARENT, this::confirmSave);
        save.setEnabled(false);
        toolbar.addView(save);
        root.addView(toolbar);

        editor = new EditText(this);
        editor.setId(android.R.id.edit);
        editor.setSaveEnabled(false);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTextColor(ink);
        editor.setHintTextColor(palette.muted());
        editor.setTextSize(16);
        editor.setSingleLine(false);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        editor.setEnabled(false);
        setEditorMode(detected);
        editor.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        editor.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        var scroll = new android.widget.ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(editor, new android.widget.FrameLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        editor.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                if (!loaded) return;
                dirty = true;
                save.setEnabled(!busy);
                scheduleHighlight();
            }
        });

        if (state != null && state.getString("mode") != null) {
            override = CodeSyntax.Mode.valueOf(state.getString("mode"));
        }
        if (getLastNonConfigurationInstance() instanceof Draft draft && uri.equals(draft.uri())) {
            encoding = draft.encoding();
            originalHash = draft.hash();
            showText(draft.text());
            dirty = true;
            save.setEnabled(true);
            editor.setSelection(Math.max(0, draft.start()), Math.max(0, draft.end()));
        } else load(null);
    }

    private record Draft(Uri uri, String text, TextEncoding encoding, byte[] hash, int start, int end) {}

    @Override public Object onRetainNonConfigurationInstance() {
        return loaded && dirty ? new Draft(uri, editor.getText().toString(), encoding, originalHash,
                editor.getSelectionStart(), editor.getSelectionEnd()) : null;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (override != null) state.putString("mode", override.name());
    }

    private void chooseSyntax() {
        CodeSyntax.Mode[] modes = CodeSyntax.Mode.values();
        String[] labels = new String[modes.length + 1];
        labels[0] = getString(R.string.view_auto);
        for (int i = 0; i < modes.length; i++) labels[i + 1] = syntaxName(modes[i]);
        new CaptureProtection.DialogBuilder(this).setTitle(R.string.editor_syntax)
                .setSingleChoiceItems(labels, override == null ? 0 : override.ordinal() + 1, (dialog, selected) -> {
                    override = selected == 0 ? null : modes[selected - 1];
                    dialog.dismiss();
                    if (loaded) scheduleHighlight();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void chooseEncoding() {
        if (busy) return;
        TextEncoding[] encodings = TextEncoding.values();
        String[] labels = java.util.Arrays.stream(encodings).map(TextEncoding::label).toArray(String[]::new);
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.editor_encoding), labels, (dialog, index) -> {
            if (!dirty) load(encodings[index]);
            else new CaptureProtection.DialogBuilder(this).setMessage(R.string.discard_changes).setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.discard, (confirm, action) -> load(encodings[index])).show();
        }).setNegativeButton(R.string.cancel, null).show();
    }

    private String syntaxName(CodeSyntax.Mode mode) {
        return switch (mode) {
            case NONE -> getString(R.string.editor_plain);
            case CONFIG -> getString(R.string.editor_config);
            default -> mode.label;
        };
    }

    private void setEditorMode(CodeSyntax.Mode mode) {
        if (displayed == mode) return;
        displayed = mode;
        boolean code = mode != CodeSyntax.Mode.NONE;
        editor.setTypeface(code ? Typeface.MONOSPACE : Typeface.DEFAULT);
        editor.setLayoutDirection(code ? View.LAYOUT_DIRECTION_LTR : View.LAYOUT_DIRECTION_INHERIT);
        editor.setTextDirection(code ? View.TEXT_DIRECTION_LTR : View.TEXT_DIRECTION_FIRST_STRONG);
        editor.setContentDescription(getString(code ? R.string.editor_code_content : R.string.text_content));
        UiControls.describe(syntax, getString(R.string.editor_syntax_status, syntaxName(mode)));
    }

    private void scheduleHighlight() {
        revision++;
        editor.removeCallbacks(queueSyntax);
        if (pendingHighlight != null) pendingHighlight.cancel(true);
        editor.postDelayed(queueSyntax, editor.length() > 32768 ? 450 : 160);
    }

    private void highlight() {
        String source = editor.getText().toString();
        int request = revision;
        CodeSyntax.Mode manual = override;
        pendingHighlight = highlighter.submit(() -> {
            CodeSyntax.Mode mode = manual == null ? CodeSyntax.resolve(detected, source) : manual;
            var tokens = CodeSyntax.scan(source, mode);
            if (Thread.currentThread().isInterrupted()) return;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || request != revision) return;
                setEditorMode(mode);
                Editable buffer = editor.getText();
                for (var span : buffer.getSpans(0, buffer.length(), SyntaxColor.class)) buffer.removeSpan(span);
                for (var token : tokens) {
                    buffer.setSpan(new SyntaxColor(color(token.kind())), token.start(), token.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            });
        });
    }

    private int color(CodeSyntax.Kind kind) {
        return switch (kind) {
            case KEYWORD -> palette.light() ? 0xff71358c : 0xffdba9fa;
            case STRING -> palette.light() ? 0xff246032 : 0xffa6e3a1;
            case COMMENT -> palette.muted();
            case NUMBER -> palette.light() ? 0xff894300 : 0xffffbd8c;
            case TAG -> palette.light() ? 0xff244e8d : 0xff97c4ff;
            case PROPERTY -> palette.light() ? 0xff175c67 : 0xff80dce3;
            case VARIABLE -> palette.light() ? 0xff8a3157 : 0xfff3abc5;
        };
    }

    private static final class SyntaxColor extends ForegroundColorSpan {
        SyntaxColor(int color) { super(color); }
    }

    private void showText(String content) {
        editor.setText(content);
        loaded = true;
        editor.setEnabled(true);
        save.setEnabled(dirty);
        scheduleHighlight();
    }

    private byte[] read() throws IOException {
        try (var input = RemoteDocumentsProvider.openTransferInput(getContentResolver(), uri, null)) {
            if (input == null) throw new IOException("Missing document");
            byte[] bytes = input.readNBytes(LIMIT + 1);
            if (bytes.length > LIMIT) {
                Arrays.fill(bytes, (byte) 0);
                throw new IOException("Text limit");
            }
            return bytes;
        }
    }

    private static byte[] hash(byte[] bytes) throws java.security.NoSuchAlgorithmException {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    private void load(TextEncoding requested) {
        busy = true;
        editor.setEnabled(false);
        save.setEnabled(false);
        worker.execute(() -> {
            try {
                byte[] bytes = read();
                TextEncoding detectedEncoding;
                String content;
                byte[] digest;
                try {
                    detectedEncoding = requested == null ? TextEncoding.detect(bytes) : requested;
                    content = detectedEncoding.decode(bytes);
                    if (content.indexOf(0) >= 0) throw new IOException("Binary document");
                    digest = hash(bytes);
                } finally { Arrays.fill(bytes, (byte) 0); }
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    originalHash = digest;
                    encoding = detectedEncoding;
                    busy = false;
                    loaded = false;
                    dirty = false;
                    showText(content);
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    busy = false;
                    editor.setEnabled(loaded);
                    save.setEnabled(dirty && loaded);
                    new CaptureProtection.DialogBuilder(this).setMessage(R.string.text_load_error)
                            .setNeutralButton(R.string.editor_encoding, (dialog, which) -> chooseEncoding())
                            .setPositiveButton(R.string.ok, (dialog, which) -> { if (!loaded) finish(); }).show();
                });
            }
        });
    }

    private void confirmSave() {
        if (!loaded || busy || !dirty) return;
        if (container && !ContainerDocumentProvider.canReplace(uri)) {
            saveCopy();
            return;
        }
        var dialog = new CaptureProtection.DialogBuilder(this).setMessage(R.string.save_warning).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, (notice, which) -> write(null));
        dialog.setNeutralButton(R.string.container_export, (notice, which) -> saveCopy());
        dialog.show();
    }

    private void saveCopy() {
        startActivityForResult(new android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                .setType(FileTypes.mime(getIntent().getStringExtra("name"), null))
                .putExtra(android.content.Intent.EXTRA_TITLE, getIntent().getStringExtra("name")), SAVE_COPY);
    }

    @Override protected void onActivityResult(int request, int result, android.content.Intent data) {
        super.onActivityResult(request, result, data);
        if (request == SAVE_COPY && result == RESULT_OK && data != null && data.getData() != null
                && loaded && dirty && !busy) write(data.getData());
    }

    private void writeDocument(Uri target, byte[] bytes) throws IOException {
        if (RemoteDocumentsProvider.isRemote(target)) {
            RemoteDocumentsProvider.write(target, new java.io.ByteArrayInputStream(bytes),
                    () -> Thread.currentThread().isInterrupted(), ignored -> {});
            return;
        }
        try (var output = getContentResolver().openOutputStream(target, "wt")) {
            if (output == null) throw new IOException("Missing document");
            output.write(bytes);
        }
    }

    private void saveOriginal(byte[] bytes, byte[] previous) throws IOException {
        try {
            writeDocument(uri, bytes);
            byte[] saved = read();
            try {
                if (!Arrays.equals(saved, bytes)) throw new IOException("Incomplete save");
            } finally { Arrays.fill(saved, (byte) 0); }
        } catch (IOException failure) {
            if (!RemoteDocumentsProvider.isRemote(uri)) {
                try {
                    byte[] current = read();
                    try {
                        if (current.length < bytes.length && Arrays.equals(current, 0, current.length,
                                bytes, 0, current.length) && !Arrays.equals(current, previous)) {
                            writeDocument(uri, previous);
                        }
                    } finally { Arrays.fill(current, (byte) 0); }
                } catch (IOException recovery) { failure.addSuppressed(recovery); }
            }
            throw failure;
        }
    }

    private void write(Uri copy) {
        byte[] bytes;
        try { bytes = encoding.encode(editor.getText().toString()); }
        catch (java.nio.charset.CharacterCodingException unsupported) {
            new CaptureProtection.DialogBuilder(this).setMessage(R.string.editor_unmappable).setPositiveButton(R.string.ok, null).show();
            return;
        }
        if (bytes.length > LIMIT) {
            Arrays.fill(bytes, (byte) 0);
            new CaptureProtection.DialogBuilder(this).setMessage(R.string.text_size_error).setPositiveButton(R.string.ok, null).show();
            return;
        }
        if (container && copy == null && !ContainerDocumentProvider.acceptsSize(uri, bytes.length)) {
            Arrays.fill(bytes, (byte) 0);
            saveCopy();
            return;
        }
        busy = true;
        save.setEnabled(false);
        editor.setEnabled(false);
        worker.execute(() -> {
            byte[] updated = null;
            int message = R.string.text_save_error;
            try {
                if (container && copy == null) {
                    if (ContainerDocumentProvider.replace(uri, bytes, originalHash)) {
                        updated = hash(bytes);
                        message = R.string.saved_text;
                    } else message = R.string.text_changed;
                } else {
                    if (copy == null) {
                        byte[] previous = read();
                        try {
                            if (!Arrays.equals(originalHash, hash(previous))) {
                                message = R.string.text_changed;
                            } else {
                                saveOriginal(bytes, previous);
                                updated = hash(bytes);
                                message = R.string.saved_text;
                            }
                        } finally { Arrays.fill(previous, (byte) 0); }
                    } else {
                        writeDocument(copy, bytes);
                        updated = hash(bytes);
                        message = R.string.container_export_done;
                    }
                }
            } catch (Exception failure) {
                // Preserve the editor contents so the user can recover them.
            } finally { Arrays.fill(bytes, (byte) 0); }
            byte[] digest = updated;
            int result = message;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                busy = false;
                editor.setEnabled(true);
                if (digest != null) {
                    if (copy == null) originalHash = digest;
                    dirty = false;
                    Toast.makeText(this, result, Toast.LENGTH_SHORT).show();
                } else new CaptureProtection.DialogBuilder(this).setMessage(result).setPositiveButton(R.string.ok, null).show();
                save.setEnabled(dirty);
            });
        });
    }

    @Override public void onBackPressed() {
        if (busy) return;
        if (dirty) new CaptureProtection.DialogBuilder(this).setMessage(R.string.discard_changes).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.discard, (dialog, which) -> finish()).show();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (editor != null) editor.removeCallbacks(queueSyntax);
        highlighter.shutdownNow();
        worker.shutdownNow();
        super.onDestroy();
    }
}

