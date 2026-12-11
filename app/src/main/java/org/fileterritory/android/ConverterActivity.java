package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ConverterActivity extends Activity {
    private static final int PICK = 70, SAVE = 71;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private Appearance.Palette palette;
    private LinearLayout content, settings;
    static final String OCR_ONLY = "ocr_only";
    private boolean ocrOnly;
    private Uri source;
    private String name, extension;
    private ConversionFormats.Category category;
    private List<ConversionFormats.Format> targets = List.of();
    private Spinner output;
    private Choice quality, edge, height, fps, bitrate, sampling, channels, dpi;
    private Spinner language, scanMode;
    private String optionsKey;
    private CheckBox fullOcr;
    private AtomicBoolean cancellation;
    private Job pending;
    private record Job(ConversionFormats.Format format, ConversionFormats.MediaSettings media, PdfOcr.Settings ocr) {}
    private record Choice(Spinner spinner, int[] values) {
        int value() { return values[Math.max(0, spinner.getSelectedItemPosition())]; }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ocrOnly = getIntent().getBooleanExtra(OCR_ONLY, false);
        palette = Appearance.palette(this);
        var root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Appearance.backdrop(root, palette, Appearance.effects(this));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        var toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(palette.panel());
        toolbar.addView(UiControls.icon(this, "←", R.string.close, palette.foreground(), Color.TRANSPARENT, this::finish));
        var title = text(getString(ocrOnly ? R.string.ocr_title : R.string.converter), 20, palette.foreground());
        title.setAccessibilityHeading(true);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(toolbar);
        var scroll = new ScrollView(this);
        content = UiControls.column(this, 620);
        content.setOrientation(LinearLayout.VERTICAL);
        int inset = UiControls.dp(this, 16);
        content.setPadding(inset, inset, inset, inset);
        scroll.addView(content, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        root.requestApplyInsets();
        showHome();
        Uri uri = state == null ? getIntent().getData() : state.getParcelable("source", Uri.class);
        String titleHint = state == null ? getIntent().getStringExtra("name") : state.getString("name");
        if (state != null && state.getString("target") != null) {
            pending = new Job(ConversionFormats.Format.valueOf(state.getString("target")),
                    new ConversionFormats.MediaSettings(state.getInt("quality"), state.getInt("edge"), state.getInt("height"),
                            state.getInt("fps"), state.getInt("bitrate"), state.getInt("sampling"), state.getInt("channels")),
                    new PdfOcr.Settings(PdfOcr.Language.valueOf(state.getString("language")), state.getBoolean("force"),
                            state.getInt("dpi"), PdfOcr.ScanMode.values()[state.getInt("scan_mode")]));
        }
        if (uri != null) loadSource(uri, titleHint);
    }

    private void showHome() {
        content.removeAllViews();
        addButton(content, R.string.converter_choose, this::pick);
        if (ocrOnly) {
            content.addView(text(getString(R.string.ocr_home_note), 15, palette.muted()));
            addCard(content, getString(R.string.ocr_source_pdf), R.drawable.ic_ui_scan_text, () -> pick("application/pdf"));
            addCard(content, getString(R.string.ocr_source_image), R.drawable.ic_ui_grid, () -> pick("image/*"));
            history();
            return;
        }
        content.addView(text(getString(R.string.converter_card_note), 15, palette.muted()));
        var supported = new String[]{getString(R.string.converter_audio), getString(R.string.converter_video),
                getString(R.string.converter_image), getString(R.string.converter_documents)};
        for (int i = 0; i < supported.length; i++) {
            String mime = List.of("audio/*", "video/*", "image/*", "*/*").get(i);
            int icon = switch (i) { case 0, 1 -> R.drawable.ic_ui_play; case 2 -> R.drawable.ic_ui_grid; default -> R.drawable.ic_ui_scan_text; };
            addCard(content, supported[i], icon, () -> pick(mime));
        }
        history();
    }

    private void loadSource(Uri uri, String nameHint) {
        source = uri;
        content.removeAllViews();
        content.addView(text(getString(R.string.loading), 15, palette.muted()));
        worker.execute(() -> {
            String parsed = nameHint;
            String mime = "";
            try {
                if (parsed == null) {
                    try (var query = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                        if (query != null && query.moveToFirst()) parsed = query.getString(0);
                    }
                }
                if (parsed == null || parsed.isBlank()) parsed = "File";
                mime = FileTypes.mime(parsed, getContentResolver().getType(uri));
            } catch (RuntimeException failure) { if (parsed == null) parsed = "File"; }
            String foundName = parsed;
            String ext = FileTypes.extension(foundName);
            var found = ConversionFormats.classify(ext, mime);
            if (found == ConversionFormats.Category.NONE && FileTypes.text(foundName, mime)) found = ConversionFormats.Category.DOCUMENT;
            if (found == ConversionFormats.Category.VIDEO && FileTypes.ambiguousCodeVideo(foundName)) {
                try (var input = getContentResolver().openInputStream(uri)) {
                    if (input != null && TextEncoding.isTextSample(input.readNBytes(4096))) found = ConversionFormats.Category.DOCUMENT;
                } catch (IOException | RuntimeException ignored) {}
            }
            var foundCategory = found;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !uri.equals(source)) return;
                name = foundName;
                extension = ext;
                category = foundCategory;
                targets = ocrOnly
                        ? switch (category) {
                            case PDF, IMAGE -> List.of(ConversionFormats.Format.DOCX, ConversionFormats.Format.TXT);
                            default -> List.of();
                        }
                        : ConversionFormats.outputs(category, extension);
                showSource();
            });
        });
    }

    private void showSource() {
        content.removeAllViews();
        content.addView(text(getString(R.string.converter_choose), 14, palette.accent()));
        addCard(content, name, R.drawable.ic_ui_storage, this::pick);
        if (targets.isEmpty()) {
            content.addView(text(getString(R.string.converter_unsupported), 15, palette.muted()));
            addButton(content, R.string.converter_choose, this::pick);
            return;
        }
        output = spinner(content, R.string.converter_target, targets.stream().map(format -> format.label).toList());
        if (pending != null && targets.contains(pending.format())) output.setSelection(targets.indexOf(pending.format()));
        settings = new LinearLayout(this);
        settings.setOrientation(LinearLayout.VERTICAL);
        content.addView(settings);
        output.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                showOptions(targets.get(position));
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        showOptions(targets.get(output.getSelectedItemPosition()));
        addButton(content, ocrOnly ? R.string.ocr_action : R.string.convert_action, this::chooseDestination);
        history();
    }

    private void showOptions(ConversionFormats.Format format) {
        settings.removeAllViews();
        optionsKey = category.name() + "." + format.name() + ".";
        quality = edge = height = fps = bitrate = sampling = channels = dpi = null;
        language = scanMode = null;
        fullOcr = null;
        if (format.category == ConversionFormats.Category.VIDEO) {
            height = choice(R.string.converter_height, R.string.converter_pixels, new int[]{0, 240, 360, 480, 720, 1080, 1440, 2160}, 0);
            if (format != ConversionFormats.Format.MPEG) fps = choice(R.string.converter_fps, R.string.converter_fps_value, new int[]{0, 12, 15, 24, 25, 30, 50, 60}, 0);
            if (format != ConversionFormats.Format.ANIMATED_GIF) quality = quality();
        }
        if (format.category == ConversionFormats.Category.IMAGE) {
            if (format != ConversionFormats.Format.ICO) edge = choice(R.string.converter_image_size, R.string.converter_pixels, new int[]{0, 320, 640, 1080, 1440, 2048, 3072, 4096}, 0);
            if (format == ConversionFormats.Format.JPEG || format == ConversionFormats.Format.WEBP) quality = quality();
        }
        if (format.category == ConversionFormats.Category.AUDIO && format != ConversionFormats.Format.AMR
                || format.category == ConversionFormats.Category.VIDEO && format != ConversionFormats.Format.ANIMATED_GIF) {
            if (format != ConversionFormats.Format.WAV && format != ConversionFormats.Format.AIFF && format != ConversionFormats.Format.FLAC) {
                bitrate = choice(R.string.converter_bitrate, R.string.converter_kbps, new int[]{0, 32, 48, 64, 96, 128, 160, 192, 256, 320}, 0);
            }
            sampling = choice(R.string.converter_sampling, R.string.converter_hz, new int[]{0, 16_000, 22_050, 32_000, 44_100, 48_000}, 0);
            channels = choice(R.string.converter_channels, R.string.converter_channels_value, new int[]{0, 1, 2}, 0);
        }
        if ((category == ConversionFormats.Category.PDF || category == ConversionFormats.Category.IMAGE)
                && (format == ConversionFormats.Format.DOCX || format == ConversionFormats.Format.TXT)) {
            boolean docx = format == ConversionFormats.Format.DOCX;
            language = spinner(settings, R.string.pdf_ocr_language,
                    java.util.Arrays.stream(PdfOcr.Language.values()).map(item -> item.label).toList());
            language.setSelection(option("language", defaultLanguage().ordinal()));
            scanMode = spinner(settings, R.string.ocr_scan_mode, List.of(getString(R.string.ocr_scan_auto), getString(R.string.ocr_scan_faded), getString(R.string.ocr_scan_sparse)));
            scanMode.setSelection(option("scan_mode", 0));
            dpi = choice(R.string.converter_ocr_resolution, R.string.converter_dpi, new int[]{150, 200, 300, PdfOcr.DOCX_DPI, 420, 480}, docx ? 3 : 2);
            if (category == ConversionFormats.Category.PDF) {
                fullOcr = new CheckBox(this);
                fullOcr.setTextColor(palette.foreground());
                fullOcr.setText(R.string.pdf_ocr_all_pages);
                fullOcr.setChecked(option("force", !docx || android.os.Build.VERSION.SDK_INT < 35 ? 1 : 0) != 0);
                if (android.os.Build.VERSION.SDK_INT >= 35) settings.addView(fullOcr);
            }
            int note = docx ? R.string.pdf_ocr_layout_note : R.string.pdf_ocr_text_note;
            settings.addView(text(getString(note), 13, palette.muted()));
        }
    }

    private Choice quality() { return choice(R.string.converter_quality, R.string.converter_percent, new int[]{40, 55, 70, 80, 90, 100}, 3); }

    private Choice choice(int label, int unit, int[] values, int initial) {
        var labels = new java.util.ArrayList<String>();
        for (int value : values) labels.add(value == 0 ? getString(R.string.system) : getString(unit, value));
        var spinner = spinner(settings, label, labels);
        int saved = option(Integer.toString(label), values[initial]);
        for (int i = 0; i < values.length; i++) if (values[i] == saved) initial = i;
        spinner.setSelection(initial);
        spinner.setTag(Integer.toString(label));
        return new Choice(spinner, values);
    }

    private int option(String key, int fallback) {
        return getSharedPreferences("conversion_options", 0).getInt(optionsKey + key, fallback);
    }

    private Spinner spinner(LinearLayout parent, int label, List<String> names) {
        parent.addView(text(getString(label), 14, palette.muted()));
        var control = new Spinner(this);
        control.setMinimumHeight(UiControls.dp(this, 48));
        control.setContentDescription(getString(label));
        var adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, names) {
            @Override public android.view.View getView(int position, android.view.View view, android.view.ViewGroup group) {
                TextView item = (TextView) super.getView(position, view, group);
                item.setTextColor(palette.foreground());
                return item;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        control.setAdapter(adapter);
        parent.addView(control, new LinearLayout.LayoutParams(-1, -2));
        return control;
    }

    private TextView text(String value, int size, int color) {
        var label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setPaddingRelative(0, UiControls.dp(this, 8), 0, UiControls.dp(this, 4));
        return label;
    }

    private void addButton(LinearLayout parent, int label, Runnable click) {
        Button button = UiControls.text(this, getText(label), palette.foreground(), palette.tile(), palette.accent(), click);
        var layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = UiControls.dp(this, 12);
        parent.addView(button, layout);
    }

    private void addCard(LinearLayout parent, String label, int icon, Runnable click) {
        Button card = UiControls.text(this, label, palette.foreground(), palette.panel(), palette.accent(), click);
        card.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        card.setBackground(UiControls.ripple(this, Appearance.card(this, palette, Appearance.effects(this)), palette.accent()));
        card.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, R.drawable.ic_ui_next, 0);
        card.setCompoundDrawablePadding(UiControls.dp(this, 12));
        card.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(palette.accent()));
        var layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = UiControls.dp(this, 8);
        parent.addView(card, layout);
    }

    private void pick() { pick("*/*"); }
    private void pick(String mime) {
        if (!android.os.Environment.isExternalStorageManager()) {
            new CaptureProtection.DialogBuilder(this).setTitle(R.string.converter_choose)
                    .setPositiveButton(R.string.storage_permission_title, (dialog, which) -> {
                        try { startActivityForResult(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName())), 79); }
                        catch (RuntimeException failure) { systemPick(mime); }
                    }).setNeutralButton(R.string.system, (dialog, which) -> systemPick(mime))
                    .setNegativeButton(R.string.cancel, null).show();
            return;
        }
        var volumes = new java.util.ArrayList<String>();
        var names = new java.util.ArrayList<String>();
        volumes.add("primary");
        names.add(getString(R.string.internal_storage));
        for (var volume : StorageVolumes.removable(this)) {
            if (volume.mounted() && volume.id() != null) { volumes.add(volume.id()); names.add(volume.name()); }
        }
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.converter_choose),
                names.toArray(String[]::new), (dialog, which) -> {
                    var tree = DocumentsContract.buildTreeDocumentUri(LocalDocumentsProvider.AUTHORITY, volumes.get(which));
                    new LocalFolderPicker(this, worker, tree, names.get(which), (id, label) ->
                            loadSource(DocumentsContract.buildDocumentUriUsingTree(tree, id), label))
                            .showFiles((name, type) -> {
                                String resolved = FileTypes.mime(name, type);
                                if (ocrOnly && ConversionFormats.classify(FileTypes.extension(name), resolved) == ConversionFormats.Category.IMAGE) return !mime.equals("application/pdf");
                                if (ocrOnly && !resolved.equals("application/pdf")) return false;
                                return mime.equals("*/*") || (mime.endsWith("/*") ? resolved.startsWith(mime.substring(0, mime.length()-1)) : resolved.equals(mime));
                            });
                }).setNeutralButton(R.string.system, (dialog, which) -> systemPick(mime))
                .setNegativeButton(R.string.cancel, null).show();
    }

    private void systemPick(String mime) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(mime).addCategory(Intent.CATEGORY_OPENABLE);
        if (ocrOnly && mime.equals("*/*")) intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", "image/*"});
        try { startActivityForResult(intent, PICK); }
        catch (RuntimeException unavailable) { message(R.string.error); }
    }

    private static int chosen(Choice control, int fallback) { return control == null ? fallback : control.value(); }

    private PdfOcr.Language defaultLanguage() {
        return switch (getResources().getConfiguration().getLocales().get(0).getLanguage()) {
            case "ru" -> PdfOcr.Language.RUSSIAN;
            default -> PdfOcr.Language.ENGLISH;
        };
    }

    private void chooseDestination() {
        if (pending != null || cancellation != null || targets.isEmpty()) return;
        var format = targets.get(output.getSelectedItemPosition());
        int selectedLanguage = language == null ? defaultLanguage().ordinal() : language.getSelectedItemPosition();
        pending = new Job(format, new ConversionFormats.MediaSettings(chosen(quality, 80), chosen(edge, 0), chosen(height, 0),
                chosen(fps, 0), chosen(bitrate, 0), chosen(sampling, 0), chosen(channels, 0)),
                new PdfOcr.Settings(PdfOcr.Language.values()[selectedLanguage], fullOcr == null || fullOcr.isChecked(),
                        chosen(dpi, 300), PdfOcr.ScanMode.values()[scanMode == null ? 0 : scanMode.getSelectedItemPosition()]));
        var preferences = getSharedPreferences("conversion_options", 0).edit();
        for (Choice item : new Choice[]{quality, edge, height, fps, bitrate, sampling, channels, dpi}) {
            if (item != null) preferences.putInt(optionsKey + item.spinner().getTag(), item.value());
        }
        preferences.putInt(optionsKey + "language", selectedLanguage).putInt(optionsKey + "scan_mode", pending.ocr().scanMode().ordinal())
                .putInt(optionsKey + "force", pending.ocr().forceOcr() ? 1 : 0).apply();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        if (!ZipWriter.validName(base)) base = "File";
        if (format.extension.equals(extension)) base += "-converted";
        var action = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(format.mime)
                .putExtra(Intent.EXTRA_TITLE, base + "." + format.extension);
        try { startActivityForResult(action, SAVE); }
        catch (RuntimeException unavailable) { pending = null; message(R.string.error); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
        if (request == 79 && android.os.Environment.isExternalStorageManager()) { pick(); return; }
        if (request == PICK && uri != null) {
            try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (SecurityException ignored) {}
            loadSource(uri, null);
        }
        if (request != SAVE) return;
        Job job = pending;
        pending = null;
        if (uri == null || job == null || source == null) return;
        if (sameDocument(source, uri)) { message(R.string.error); return; }
        if (extension == null || category == null) {
            // Resolve restored source metadata before starting the file job.
            worker.execute(() -> runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed() && extension != null && category != null) convert(uri, job);
            }));
        } else convert(uri, job);
    }

    private boolean sameDocument(Uri first, Uri second) {
        return first.equals(second) || java.util.Objects.equals(first.getAuthority(), second.getAuthority())
                && DocumentsContract.isDocumentUri(this, first) && DocumentsContract.isDocumentUri(this, second)
                && DocumentsContract.getDocumentId(first).equals(DocumentsContract.getDocumentId(second));
    }

    private void convert(Uri target, Job job) {
        var stopped = new AtomicBoolean();
        cancellation = stopped;
        Uri input = source;
        String inputExtension = extension;
        var inputCategory = category;
        var progress = new ConversionProgress(this, ocrOnly ? R.string.ocr_action : R.string.convert_action, name, job.format().label, stopped);
        worker.execute(() -> {
            int completed = R.string.converter_done;
            try {
                FileConverter.convert(this, input, inputExtension, inputCategory, target, job.format(), job.media(), job.ocr(),
                        stopped::get, update -> runOnUiThread(() -> {
                            if (!stopped.get()) progress.update(update);
                        }));
            } catch (IOException | RuntimeException | LinkageError failure) {
                completed = stopped.get() ? R.string.pdf_ocr_cancelled
                        : failure instanceof PdfOcr.NoText ? R.string.pdf_ocr_no_text : R.string.converter_error;
                try { if (!DocumentsContract.deleteDocument(getContentResolver(), target)) completed = R.string.pdf_ocr_partial; }
                catch (Exception ignored) { completed = R.string.pdf_ocr_partial; }
            }
            int status = completed;
            runOnUiThread(() -> {
                cancellation = null;
                if (isFinishing() || isDestroyed()) return;
                progress.dismiss();
                if (status == R.string.converter_done) { remember(input, name); showSource(); resultActions(this, target, job.format(), R.string.converter_done); }
                else message(status);
            });
        });
    }

    private String historyKey() { return ocrOnly ? "ocr" : "converter"; }

    private org.json.JSONArray recent() {
        try { return new org.json.JSONArray(getSharedPreferences("conversion_history", 0).getString(historyKey(), "[]")); }
        catch (org.json.JSONException invalid) { return new org.json.JSONArray(); }
    }

    private void remember(Uri uri, String name) {
        var previous = recent();
        var current = new org.json.JSONArray();
        current.put(new org.json.JSONArray().put(uri.toString()).put(name));
        for (int i = 0; i < previous.length() && current.length() < 8; i++) {
            var item = previous.optJSONArray(i);
            if (item != null && !item.optString(0).equals(uri.toString())) current.put(item);
        }
        getSharedPreferences("conversion_history", 0).edit().putString(historyKey(), current.toString()).apply();
    }

    private void history() {
        var recent = recent();
        if (recent.length() == 0) return;
        content.addView(text(getString(R.string.conversion_recent), 14, palette.accent()));
        for (int i = 0; i < recent.length(); i++) {
            var item = recent.optJSONArray(i);
            if (item != null) addCard(content, item.optString(1), R.drawable.ic_ui_info, () -> loadSource(Uri.parse(item.optString(0)), item.optString(1)));
        }
    }

    static void resultActions(Activity owner, Uri target, ConversionFormats.Format format, int title) {
        int[] actions = {R.string.conversion_open_inside, R.string.conversion_open_folder,
                R.string.conversion_open_elsewhere, R.string.share_item};
        UiControls.menu(new CaptureProtection.DialogBuilder(owner).setTitle(title), actions,
                (dialog, index) -> openResult(owner, target, format, index)).setNegativeButton(R.string.close, null).show();
    }

    private static void openResult(Activity owner, Uri target, ConversionFormats.Format format, int action) {
        String mime = format.mime;
        try {
            if (action == 3) {
                var share = new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, target)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                share.setClipData(android.content.ClipData.newRawUri("", target));
                owner.startActivity(Intent.createChooser(share, owner.getText(R.string.share_item)));
                return;
            }
            if (action == 1) { openResultFolder(owner, target); return; }
            if (action == 2) {
                owner.startActivity(Intent.createChooser(FileAssociations.view(target, mime), owner.getText(R.string.conversion_open_elsewhere)));
                return;
            }
            Class<?> viewer = switch (format) {
                case PDF -> PdfViewerActivity.class;
                case DOCX -> OfficeViewerActivity.class;
                case PDF_PNG, PDF_JPEG -> ZipBrowserActivity.class;
                default -> mime.startsWith("audio/") || mime.startsWith("image/") || mime.startsWith("video/")
                        ? MediaViewerActivity.class : TextEditorActivity.class;
            };
            String title = "result." + format.extension;
            try (var cursor = owner.getContentResolver().query(target, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) title = cursor.getString(0);
            }
            owner.startActivity(new Intent(owner, viewer).setDataAndType(target, mime).putExtra("name", title));
        } catch (RuntimeException unavailable) { new CaptureProtection.DialogBuilder(owner).setMessage(R.string.error).setPositiveButton(R.string.ok, null).show(); }
    }

    private static void openResultFolder(Activity owner, Uri target) {
        if (android.os.Environment.isExternalStorageManager()
                && "com.android.externalstorage.documents".equals(target.getAuthority())) {
            String id = DocumentsContract.getDocumentId(target);
            int colon = id.indexOf(':');
            if (colon >= 0) {
                String volume = id.substring(0, colon);
                if (!volume.equals("primary")) volume = "removable-" + volume;
                if (StorageVolumes.root(owner, volume) != null) {
                    int slash = id.lastIndexOf('/');
                    String parent = slash > colon ? volume + id.substring(colon, slash) : volume;
                    var tree = DocumentsContract.buildTreeDocumentUri(LocalDocumentsProvider.AUTHORITY, volume);
                    Uri folder = DocumentsContract.buildDocumentUriUsingTree(tree, parent);
                    owner.startActivity(new Intent(owner, MainActivity.class).putExtra(MainActivity.OPEN_FOLDER, folder));
                    return;
                }
            }
        }
        owner.startActivity(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, target));
    }

    private void message(int text) { new CaptureProtection.DialogBuilder(this).setMessage(text).setPositiveButton(R.string.ok, null).show(); }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelable("source", source);
        state.putString("name", name);
        if (pending == null) return;
        state.putString("target", pending.format().name());
        state.putInt("quality", pending.media().quality()); state.putInt("edge", pending.media().edge());
        state.putInt("height", pending.media().height()); state.putInt("fps", pending.media().fps());
        state.putInt("bitrate", pending.media().bitrate()); state.putInt("sampling", pending.media().sampling());
        state.putInt("channels", pending.media().channels()); state.putInt("dpi", pending.ocr().dpi()); state.putInt("scan_mode", pending.ocr().scanMode().ordinal());
        state.putString("language", pending.ocr().language().name()); state.putBoolean("force", pending.ocr().forceOcr());
    }

    @Override protected void onDestroy() {
        if (cancellation != null) cancellation.set(true);
        worker.shutdown();
        super.onDestroy();
    }
}
