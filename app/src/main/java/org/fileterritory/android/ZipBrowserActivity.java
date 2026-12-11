package org.fileterritory.android;

import android.app.Activity;
import android.content.Intent;
import java.io.IOException;

import java.io.OutputStream;

import android.app.AlertDialog;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Archive browser with extraction and ZIP copy editing. */
public final class ZipBrowserActivity extends Activity {
    private static final int MAX_ENTRIES = 20000;
    private static final int MAX_NAME_LENGTH = 4096;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ArrayList<Item> entries = new ArrayList<>();
    private final LinkedHashMap<String, List<Item>> cachedFolders = new LinkedHashMap<>(16, .75f, true);
    private int cachedFolderRows;
    private final ArrayList<Item> folderItems = new ArrayList<>();
    private final ArrayList<Item> visible = new ArrayList<>();
    private FolderScroll<String, String> scrollPositions = new FolderScroll<>();
    private ArchiveTabState workspace;
    private boolean restoreWorkspaceSelection;
    private BrowserFiles<Item> contents;
    private BrowserTabs tabs;
    private Button selectAll, selectionActions;
    private ThumbnailLoader thumbnails;
    private TextView location, empty, formatInfo;
    private int sort, filter;
    private Button filterButton;
    private String path = "";
    private boolean ready, tar, rar, sevenZip;
    private volatile boolean protectedZip;
    private char[] archivePassword;
    private Appearance.Palette palette;
    private boolean extracting;
    private String pendingEntry;
    private EditRequest pendingEdit;
    private String pendingAddFolder;
    private static final int SAVE_ENTRY = 41;
    private static final int EXTRACT_ALL = 42;
    private String pendingExtractionScope;
    private List<String> pendingMembers = List.of();
    private static final int SAVE_EDIT = 43;
    private static final int ADD_FILES = 44;
    private static final int OPEN_VOLUMES = 45;
    private volatile List<Uri> archiveVolumes = List.of();
    private volatile boolean splitArchive;

    private interface Additions {
        List<ZipEdit.Addition> load(BooleanSupplier cancelled) throws IOException;
    }

    private record EditRequest(ZipEdit.Change change, String folder, Additions additions) {}
    static final class Item {
        final String name;
        final boolean directory;
        final long packed, modified;
        long size;

        Item(String name, long size, boolean directory) {
            this(name, size, directory, -1, -1);
        }

        Item(String name, long size, boolean directory, long packed, long modified) {
            this.name = name;
            this.size = size;
            this.directory = directory;
            this.packed = packed;
            this.modified = modified;
        }
    }
    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);
        Uri uri=getIntent().getData(); if(uri==null){finish();return;}
        tar = getIntent().getBooleanExtra("tar", false);
        rar = getIntent().getBooleanExtra("rar", false);
        sevenZip = getIntent().getBooleanExtra("7z", false);
        String sourceName = getIntent().getStringExtra("name");
        splitArchive = sevenZip && ArchiveParts.firstSevenZ(sourceName) || rar && ArchiveParts.firstRar(sourceName);
        palette = Appearance.palette(this);
        workspace = ArchiveTabState.find(getIntent().getStringExtra(ArchiveTabState.TAB));
        if (workspace != null) {
            scrollPositions = workspace.scroll;
            path = workspace.folder;
            sort = workspace.sort;
            filter = workspace.filter;
            archiveVolumes = workspace.volumes;
            splitArchive |= !archiveVolumes.isEmpty();
            restoreWorkspaceSelection = true;
        }
        if(saved!=null){pendingEntry=saved.getString("entry");path=saved.getString("folder","");pendingExtractionScope=saved.getString("extraction_scope");
            var members = saved.getStringArrayList("members"); if (members != null) pendingMembers = List.copyOf(members); }
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); Appearance.backdrop(root, palette, Appearance.effects(this)); setContentView(root);
        root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return insets;});
        root.requestApplyInsets();
        addWorkspaceTabs(root);
        tabs = new BrowserTabs(this, palette, path, value -> {
            if (value.isEmpty()) return sourceName == null ? getString(R.string.folder) : sourceName;
            String name = value.substring(0, value.length() - 1);
            return name.substring(name.lastIndexOf('/') + 1);
        }, () -> ready && !extracting && pendingEdit == null && pendingAddFolder == null && pendingEntry == null
                && pendingExtractionScope == null, this::changeFolder);
        if (workspace != null) tabs.restore(workspace.folders, workspace.selectedFolder);
        root.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(palette.panel());
        toolbar.addView(UiControls.icon(this, "←", R.string.back, palette.foreground(), Color.TRANSPARENT, this::onBackPressed));
        location = new TextView(this);
        location.setTextColor(palette.foreground());
        location.setTextSize(17);
        toolbar.addView(location, new LinearLayout.LayoutParams(0, -2, 1));
        toolbar.addView(UiControls.icon(this, "⋮", R.string.zip_archive_actions, palette.foreground(), Color.TRANSPARENT,
                this::archiveActions));
        root.addView(toolbar);
        location.setAccessibilityHeading(true);
        location.setMaxLines(2);
        location.setEllipsize(android.text.TextUtils.TruncateAt.END);
        formatInfo = new TextView(this);
        formatInfo.setTextColor(palette.muted());
        formatInfo.setPadding(16, 8, 16, 8);
        root.addView(formatInfo);
        updateFormatInfo();
        addFileList(root);
        if (workspace != null) contents.restoreLayout(workspace.displayMode);
        location.setText(getIntent().getStringExtra("name"));
        if (saved != null) {
            var volumes = saved.getParcelableArrayList("volumes", Uri.class);
            if (volumes != null) {
                archiveVolumes = List.copyOf(volumes);
                if (!archiveVolumes.isEmpty()) splitArchive = true;
            }
        }
        if (splitArchive && archiveVolumes.isEmpty()) showVolumePrompt();
        else executor.execute(() -> load(uri));
    }

    private void addWorkspaceTabs(LinearLayout root) {
        var ids = getIntent().getStringArrayListExtra(ArchiveTabState.IDS);
        var titles = getIntent().getStringArrayListExtra(ArchiveTabState.TITLES);
        if (workspace == null || ids == null || titles == null || ids.size() != titles.size()) return;
        String current = getIntent().getStringExtra(ArchiveTabState.TAB);
        var scroll = new android.widget.HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        var bar = new LinearLayout(this);
        int margin = UiControls.dp(this, 4);
        bar.setPaddingRelative(margin * 2, margin, margin * 2, margin);
        scroll.addView(bar);
        var storage = UiControls.text(this, getString(R.string.storage), palette.foreground(),
                palette.panel(), palette.accent(), () -> switchWorkspaceTab(null));
        bar.addView(storage);
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            boolean active = id.equals(current);
            var button = UiControls.text(this, titles.get(i), active ? palette.accent() : palette.foreground(),
                    active ? palette.tile() : palette.panel(), palette.accent(), () -> {
                        if (!active) switchWorkspaceTab(id);
                    });
            button.setSelected(active);
            button.setSingleLine(true);
            button.setMaxWidth(UiControls.dp(this, 120));
            button.setEllipsize(android.text.TextUtils.TruncateAt.END);
            var size = new LinearLayout.LayoutParams(-2, -2);
            size.setMarginStart(margin);
            bar.addView(button, size);
            if (active) scroll.post(() -> button.requestRectangleOnScreen(
                    new android.graphics.Rect(0, 0, button.getWidth(), button.getHeight()), false));
        }
        root.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
    }

    private void switchWorkspaceTab(String id) {
        if (extracting || pendingEdit != null || pendingAddFolder != null
                || pendingEntry != null || pendingExtractionScope != null) return;
        setResult(RESULT_OK, new Intent().putExtra(ArchiveTabState.TARGET, id));
        finish();
    }

    @Override public void finish() {
        if (workspace != null && ready && contents != null) {
            if (rememberScroll()) scrollPositions.save(path, contents.list(), this::scrollItem);
            workspace.folder = path;
            workspace.folders = tabs.folders();
            workspace.selectedFolder = tabs.selectedFolder();
            workspace.sort = sort;
            workspace.filter = filter;
            workspace.displayMode = contents.layoutPreference();
            workspace.selected = contents.selection().stream().map(ZipBrowserActivity::selectionKey)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            workspace.volumes = archiveVolumes;
        }
        super.finish();
    }

    private static String selectionKey(Item item) { return item.directory ? item.name + "/" : item.name; }

    private void addFileList(LinearLayout root) {
        Button search = UiControls.searchButton(this, palette, this::chooseArchiveSearch);
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        LinearLayout strip = new LinearLayout(this);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setBackgroundColor(palette.panel());
        strip.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        strip.addView(UiControls.icon(this, "⇅", R.string.sort, palette.foreground(), Color.TRANSPARENT, this::chooseSort));
        filterButton = UiControls.icon(this, "≡", R.string.filter_label, palette.foreground(), Color.TRANSPARENT, this::chooseFilter);
        strip.addView(filterButton);
        strip.addView(UiControls.icon(this, "▦", R.string.view_mode, palette.foreground(), Color.TRANSPARENT,
                () -> contents.chooseLayout(true)));
        selectAll = UiControls.icon(this, "☑", R.string.select_all, palette.foreground(), Color.TRANSPARENT,
                () -> { if (!extracting) contents.toggleAll(); });
        strip.addView(selectAll);
        selectionActions = UiControls.icon(this, "⋮", R.string.browser_selection_actions, palette.foreground(), Color.TRANSPARENT,
                this::selectedActions);
        strip.addView(selectionActions);
        root.addView(strip);
        empty = new TextView(this);
        empty.setText(R.string.loading);
        empty.setTextColor(palette.muted());
        empty.setPadding(20, 20, 20, 20);
        empty.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(empty);
        thumbnails = new ThumbnailLoader(this);
        contents = new BrowserFiles<>(this, palette, item -> item.name, item -> {
            String size = item.size < 0 ? getString(R.string.unknown) : Formatter.formatFileSize(this, item.size);
            return item.directory ? getString(R.string.folder) + " · " + size : size;
        }, this::archiveMime, item -> item.directory, item -> {
            if (extracting || pendingEdit != null || pendingAddFolder != null) return;
            if (item.directory) changeFolder(path + item.name + "/");
            else entryActions(item);
        }, this::entryActions, this::thumbnail, this::updateSelection);
        root.addView(contents, new LinearLayout.LayoutParams(-1, 0, 1));
        updateSelection();
    }

    private String archiveMime(Item item) { return item.directory ? null : FileTypes.mime(item.name, null); }

    private void thumbnail(android.widget.ImageView image, Item item) {
        String member = path + item.name;
        Uri source = getIntent().getData();
        record Key(String name, long modified, long size) {}
        thumbnails.bindStream(image, new Key(member, item.modified, item.size), archiveMime(item), item.size, limit -> {
            if (streamed()) {
                byte[][] bytes = {null};
                readStreamFile(source, member, limit, () -> Thread.currentThread().isInterrupted(),
                        (entry, input) -> bytes[0] = input.readNBytes(limit + 1));
                return bytes[0];
            }
            try (var descriptor = getContentResolver().openFileDescriptor(source, "r")) {
                if (descriptor == null) return null;
                try (var zip = new ZipFile(new File("/proc/self/fd/" + descriptor.getFd()))) {
                    var record = zip.getEntry(member);
                    if (record == null || record.getSize() != limit) return null;
                    try (var input = zip.getInputStream(record)) { return input.readNBytes(limit + 1); }
                }
            }
        });
    }

    private void updateSelection() {
        int count = contents.selection().size();
        selectionActions.setEnabled(count > 0);
        selectionActions.setContentDescription(getString(R.string.selection_actions, count));
        selectAll.setEnabled(!visible.isEmpty());
        selectAll.setContentDescription(getString(count > 0 && count == visible.size() ? R.string.clear_selection : R.string.select_all));
    }

    private void selectedActions() {
        var selected = contents.selection();
        if (extracting || selected.isEmpty()) return;
        String[] options = {getString(R.string.archive_extract_selected), getString(R.string.clear_selection)};
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(getString(R.string.selection_actions, selected.size())), options,
                (dialog, which) -> {
                    if (which == 0) chooseExtractionFolder(path,
                            selected.stream().map(item -> path + item.name + (item.directory ? "/" : "")).toList());
                    else contents.clearSelection();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void chooseSort() {
        int[] fields = streamed() ? FileViewOptions.SORT_FIELDS : new int[]{
                R.string.sort_name, R.string.sort_size, R.string.sort_date, R.string.sort_type, R.string.property_packed};
        FileViewOptions.sort(this, palette, true, fields, sort / 2, (sort & 1) != 0, which -> {
            if (rememberScroll()) scrollPositions.save(path, contents.list(), this::scrollItem);
            sort = which;
            showRows();
            if (rememberScroll()) scrollPositions.restore(path, contents.list(), this::scrollItem);
        });
    }

    private void chooseFilter() {
        FileViewOptions.filter(this, palette, true, filter, choice -> {
            filter = choice;
            showRows();
        });
    }
    private boolean safeName(String name){if(name==null||name.length()>MAX_NAME_LENGTH||name.startsWith("/")||name.indexOf('\\')>=0||name.indexOf('\0')>=0)return false;for(String part:name.split("/"))if(part.equals(".")||part.equals(".."))return false;return true;}
    private void load(Uri uri) {
        ArrayList<Item> loaded = new ArrayList<>();
        try {
            int skipped;
            if (streamed()) {
                skipped = readStreamArchive(uri, true, () -> false, (entry, input) ->
                        loaded.add(new Item(entry.name(), entry.size(), entry.directory(), -1, entry.modified())));
            } else {
                int rejected = 0;
                try (ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(uri, "r")) {
                    if (descriptor == null) throw new IOException("No source descriptor");
                    try (ZipFile zip = new ZipFile(new File("/proc/self/fd/" + descriptor.getFd()))) {
                        Enumeration<? extends ZipEntry> all = zip.entries();
                        int count = 0;
                        while (all.hasMoreElements()) {
                            if (Thread.currentThread().isInterrupted()) return;
                            if (++count > MAX_ENTRIES) throw new IOException("Too many entries");
                            ZipEntry entry = all.nextElement();
                            String name = entry.getName();
                            if (!safeName(name)) { rejected++; continue; }
                            if (!name.isEmpty()) loaded.add(new Item(name, entry.getSize(), entry.isDirectory(),
                                    entry.getCompressedSize(), entry.getTime()));
                        }
                    }
                }
                skipped = rejected;
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                entries.clear();
                entries.addAll(loaded);
                cachedFolders.clear();
                cachedFolderRows = 0;
                if (!path.isEmpty() && entries.stream().noneMatch(item -> item.name.startsWith(path))) {
                    path = "";
                    tabs.update(path);
                }
                ready = true;
                updateFormatInfo();
                showFolder();
                if (skipped > 0) new CaptureProtection.DialogBuilder(this)
                        .setMessage(getString(streamed() ? R.string.stream_archive_skipped : R.string.zip_skipped, skipped))
                        .setPositiveButton(R.string.ok, null).show();
            });
        } catch (Exception unavailable) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                String cause = java.util.Objects.toString(unavailable.getMessage(), "").toLowerCase(Locale.ROOT);
                if (unavailable instanceof org.apache.commons.compress.PasswordRequiredException
                        || (!streamed() && cause.contains("encrypted"))) {
                    askArchivePassword();
                    return;
                }
                boolean encryptedRar = unavailable instanceof NativeArchive.RarPasswordUnsupported || (rar && cause.contains("encrypt"));
                int error = encryptedRar
                        ? R.string.rar_password_unsupported : hasArchivePassword() ? R.string.archive_password_failed
                        : sevenZip ? R.string.sevenz_error : rar ? R.string.rar_error : tar ? R.string.tar_error : R.string.zip_error;
                var dialog = new CaptureProtection.DialogBuilder(this).setMessage(error)
                        .setPositiveButton(R.string.close, (notice, action) -> finish()).setCancelable(false);
                if (canUsePassword()) dialog.setNeutralButton(R.string.archive_password, (notice, action) -> askArchivePassword());
                if (encryptedRar && !splitArchive) dialog.setNeutralButton(R.string.open_external, (notice, action) -> {
                    Intent external = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.rar")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try { startActivity(Intent.createChooser(external, getText(R.string.open_external))); }
                    catch (RuntimeException unavailableApp) { reportExtraction(R.string.error); }
                    finish();
                });
                if (splitArchive || canAttachZipVolumes()) {
                    dialog.setNegativeButton(R.string.archive_volumes, (notice, action) -> showVolumePrompt());
                }
                dialog.show();
            });
        }
    }

    private boolean streamed() { return tar || rar || sevenZip || protectedZip || splitArchive; }

    private boolean canUsePassword() { return !tar && !rar && (!splitArchive || sevenZip); }

    private boolean canAttachZipVolumes() {
        String name = getIntent().getStringExtra("name");
        return !splitArchive && !tar && !rar && !sevenZip && !protectedZip && name != null
                && FileTypes.extension(name).equals("zip");
    }

    private synchronized void replaceArchivePassword(char[] password) {
        if (archivePassword != null) java.util.Arrays.fill(archivePassword, '\0');
        archivePassword = password;
    }

    private synchronized boolean hasArchivePassword() { return archivePassword != null; }

    private synchronized char[] copyArchivePassword() {
        return archivePassword == null ? null : archivePassword.clone();
    }

    private void askArchivePassword() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setHint(R.string.archive_password);
        AlertDialog dialog = new CaptureProtection.DialogBuilder(this).setTitle(R.string.archive_password)
                .setView(input).setNegativeButton(R.string.cancel, (notice, action) -> cancelPasswordPrompt())
                .setPositiveButton(R.string.ok, null).create();
        dialog.setOnCancelListener(unused -> cancelPasswordPrompt());
        dialog.setOnDismissListener(unused -> input.getText().clear());
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            var text = input.getText();
            if (text.length() == 0 || android.text.TextUtils.indexOf(text, '\0') >= 0) {
                input.setError(getString(R.string.archive_password_required));
                return;
            }
            char[] password = new char[text.length()];
            text.getChars(0, text.length(), password, 0);
            replaceArchivePassword(password);
            protectedZip = !sevenZip;
            ready = false;
            visible.clear();
            thumbnails.clear();
            contents.submit(visible);
            empty.setVisibility(View.VISIBLE);
            empty.setText(R.string.loading);
            dialog.dismiss();
            executor.execute(() -> load(getIntent().getData()));
        });
    }

    private void cancelPasswordPrompt() {
        if (!ready) finish();
    }

    private void updateFormatInfo() {
        formatInfo.setText(hasArchivePassword() ? R.string.archive_password_session : canEdit() ? R.string.zip_edit_copy
                : sevenZip ? R.string.sevenz_read_only : rar ? R.string.rar_read_only : tar ? R.string.tar_read_only : R.string.zip_read_only);
    }

    private boolean canEdit() {
        if (protectedZip || hasArchivePassword() || splitArchive) return false;
        if (tar || rar || sevenZip) return true;
        String name = getIntent().getStringExtra("name");
        String extension = name == null ? "" : FileTypes.extension(name);
        return extension.equals("zip") || extension.equals("cbz");
    }

    private int verifyLabel() {
        if (sevenZip) return R.string.sevenz_verify;
        if (rar) return R.string.rar_verify;
        return tar ? R.string.tar_verify : R.string.zip_verify;
    }

    private int readStreamArchive(Uri uri, java.util.function.BooleanSupplier cancelled, StreamArchive.Visitor reader)
            throws IOException {
        return readStreamArchive(uri, false, cancelled, reader);
    }

    private int readStreamArchive(Uri uri, boolean probePassword, java.util.function.BooleanSupplier cancelled,
            StreamArchive.Visitor reader) throws IOException {
        if (splitArchive) return readVolumes(probePassword, cancelled, reader);
        if (sevenZip) {
            var descriptor = getContentResolver().openFileDescriptor(uri, "r");
            if (descriptor == null) throw new IOException("No archive descriptor");
            char[] password = copyArchivePassword();
            try (var input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
                return SevenZArchive.scan(input.getChannel(), password, probePassword, cancelled, reader);
            } finally {
                if (password != null) java.util.Arrays.fill(password, '\0');
            }
        }
        if (rar || protectedZip) {
            char[] password = copyArchivePassword();
            try (var descriptor = getContentResolver().openFileDescriptor(uri, "r")) {
                if (descriptor == null) throw new IOException("No archive descriptor");
                return rar ? NativeArchive.scanRar(descriptor.getFd(), cancelled, reader)
                        : NativeArchive.scanZip(descriptor.getFd(), password, probePassword, cancelled, reader);
            } finally {
                if (password != null) java.util.Arrays.fill(password, '\0');
            }
        }
        try (var input = getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("No archive stream");
            return TarArchive.scan(input, cancelled, reader);
        }
    }

    private int readVolumes(boolean probePassword, BooleanSupplier cancelled, StreamArchive.Visitor reader) throws IOException {
        var opened = new ArrayList<ParcelFileDescriptor>();
        try {
            for (Uri volume : archiveVolumes) {
                RemoteStorage.checkCancelled(cancelled);
                var descriptor = getContentResolver().openFileDescriptor(volume, "r");
                if (descriptor == null) throw new IOException("Missing volume descriptor");
                opened.add(descriptor);
            }
            if (rar) return NativeArchive.scanRarVolumes(opened.stream().map(ParcelFileDescriptor::getFd).toList(), cancelled, reader);
            var channels = opened.stream().map(ParcelFileDescriptor.AutoCloseInputStream::new)
                    .map(java.io.FileInputStream::getChannel).toArray(java.nio.channels.SeekableByteChannel[]::new);
            char[] password = copyArchivePassword();
            try (var channel = sevenZip ? org.apache.commons.compress.utils.MultiReadOnlySeekableByteChannel.forSeekableByteChannels(channels)
                    : org.apache.commons.compress.archivers.zip.ZipSplitReadOnlySeekableByteChannel.forOrderedSeekableByteChannels(channels)) {
                return sevenZip ? SevenZArchive.scan(channel, password, probePassword, cancelled, reader)
                        : SplitZipArchive.scan(channel, cancelled, reader);
            } finally {
                if (password != null) java.util.Arrays.fill(password, '\0');
            }
        } finally {
            for (var descriptor : opened) try { descriptor.close(); } catch (IOException ignored) {}
        }
    }

    private void showVolumePrompt() {
        Runnable cancelled = () -> { if (!ready) finish(); };
        new CaptureProtection.DialogBuilder(this).setTitle(R.string.archive_volumes).setMessage(R.string.archive_volumes_message)
                .setNegativeButton(R.string.cancel, (dialog, which) -> cancelled.run()).setOnCancelListener(dialog -> cancelled.run())
                .setPositiveButton(R.string.ok, (dialog, which) -> {
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    try { startActivityForResult(pick, OPEN_VOLUMES); }
                    catch (RuntimeException failure) { reportExtraction(R.string.error); cancelled.run(); }
                }).show();
    }

    private void openVolumes(Intent selected) {
        Uri first = getIntent().getData();
        var picked = new java.util.LinkedHashSet<Uri>();
        if (selected.getData() != null) picked.add(selected.getData());
        var clips = selected.getClipData();
        if (clips != null) {
            if (clips.getItemCount() > ArchiveParts.LIMIT) { reportExtraction(R.string.archive_volumes_error); showVolumePrompt(); return; }
            for (int i = 0; i < clips.getItemCount(); i++) {
                Uri uri = clips.getItemAt(i).getUri();
                if (uri != null) picked.add(uri);
            }
        }
        executor.execute(() -> {
            try {
                var names = new java.util.LinkedHashMap<Uri, String>();
                for (Uri candidate : picked) names.put(candidate, archiveAddition(candidate).name());
                String sourceName = getIntent().getStringExtra("name");
                archiveVolumes = rar || sevenZip ? ArchiveParts.order(sourceName, first, names, rar)
                        : ArchiveParts.orderZip(sourceName, first, names);
                splitArchive = true;
                load(first);
            } catch (IOException | RuntimeException problem) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    reportExtraction(R.string.archive_volumes_error);
                    showVolumePrompt();
                });
            }
        });
    }

    private void readStreamFile(Uri uri, String path, long limit, java.util.function.BooleanSupplier cancelled,
            StreamArchive.Visitor reader) throws IOException {
        boolean[] found = {false};
        readStreamArchive(uri, cancelled, (entry, input) -> {
            if (!path.equals(entry.name())) return;
            if (found[0] || entry.directory() || entry.size() > limit) throw new IOException("Unsupported archive member");
            found[0] = true;
            reader.visit(entry, input);
        });
        if (!found[0]) throw new IOException("Missing archive member");
    }
    private void showFolder(){
        if (!ready) return;
        location.setText(path.isEmpty() ? getIntent().getStringExtra("name") : path);
        folderItems.clear();
        folderItems.addAll(cachedChildren());
        showRows();
        if (restoreWorkspaceSelection) {
            restoreWorkspaceSelection = false;
            if (workspace != null && path.equals(workspace.folder)) {
                contents.restoreSelection(item -> workspace.selected.contains(selectionKey(item)));
            }
        }
        if (rememberScroll()) scrollPositions.restore(path, contents.list(), this::scrollItem);
        else contents.list().setSelection(0);
    }

    private List<Item> cachedChildren() {
        List<Item> cached = cachedFolders.get(path);
        if (cached != null) return cached;
        List<Item> found = List.copyOf(collectChildren(entries, path));
        cachedFolders.put(path, found);
        cachedFolderRows += found.size();
        while (cachedFolders.size() > 64 || cachedFolderRows > MAX_ENTRIES) {
            var oldest = cachedFolders.entrySet().iterator();
            cachedFolderRows -= oldest.next().getValue().size();
            oldest.remove();
        }
        return found;
    }

    private boolean rememberScroll() {
        return getSharedPreferences("settings", 0).getBoolean("remember_scroll", true);
    }

    private String scrollItem(int index) {
        Item item = visible.get(index);
        return item.directory ? item.name + "/" : item.name;
    }

    private void changeFolder(String next) {
        if (extracting) return;
        if (rememberScroll()) scrollPositions.save(path, contents.list(), this::scrollItem);
        if (!path.equals(next)) contents.clearSelection();
        path = next;
        tabs.update(path);
        showFolder();
    }

    static java.util.Collection<Item> collectChildren(java.util.List<Item> entries, String path) {
        LinkedHashMap<String, Item> children = new LinkedHashMap<>();
        for (Item item : entries) {
            if (!item.name.startsWith(path) || item.name.length() == path.length()) continue;
            String remaining = item.name.substring(path.length());
            int slash = remaining.indexOf('/');
            if (slash == 0) continue;
            boolean directory = slash >= 0 || item.directory;
            String name = slash >= 0 ? remaining.substring(0, slash) : remaining;
            String key = (directory ? "d:" : "f:") + name;
            Item child = children.computeIfAbsent(key, ignored -> directory ? new Item(name, 0, true)
                    : new Item(name, item.size, false, item.packed, item.modified));
            if (directory && !item.directory) {
                child.size = item.size < 0 || child.size < 0 || item.size > Long.MAX_VALUE - child.size
                        ? -1 : child.size + item.size;
            }
        }
        return children.values();
    }

    private void showRows() {
        if (!ready) return;
        visible.clear();
        for (Item item : folderItems) {
            if (matchesFilter(item, filter)) visible.add(item);
        }
        Comparator<Item> byName = Comparator.comparing(item -> item.name, String.CASE_INSENSITIVE_ORDER);
        int field = sort / 2;
        Comparator<Item> order = switch (field) {
            case 1, 2, 4 -> Comparator.comparingLong(this::sortValue);
            case 3 -> Comparator.comparing(item -> java.util.Objects.toString(ContainerPreview.mime(item.name), ""));
            default -> byName;
        };
        if ((sort & 1) == 1) order = order.reversed();
        visible.sort(Comparator.comparing((Item item) -> !item.directory)
                .thenComparing(item -> field != 0 && field != 3 && sortValue(item) < 0)
                .thenComparing(order).thenComparing(byName));
        FileViewOptions.filterState(filterButton, filter, palette);
        contents.submit(visible);
        empty.setText(filter == 0 ? R.string.no_items : R.string.no_matches);
        empty.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private long sortValue(Item item) {
        return switch (sort / 2) {
            case 2 -> item.modified;
            case 4 -> item.packed;
            default -> item.size;
        };
    }

    private static boolean matchesFilter(Item item, int filter) {
        return FileViewOptions.matches(filter, item.directory, filter >= 2 && !item.directory
                ? ContainerPreview.mime(item.name) : null);
    }
    private void entryActions(Item item) {
        if (extracting || pendingEntry != null || pendingEdit != null || pendingAddFolder != null) return;
        String entryPath = path + item.name;
        ContainerPreview.Kind preview = ContainerPreview.kind(item.name);
        var labels = new ArrayList<String>();
        var actions = new ArrayList<Runnable>();
        if (!item.directory && preview != null && item.size >= 0 && item.size <= preview.limit) {
            labels.add(getString(preview == ContainerPreview.Kind.TEXT ? R.string.zip_preview_text : R.string.zip_preview_image));
            actions.add(() -> previewEntry(entryPath, item.name, preview));
        }
        if (!item.directory) {
            labels.add(getString(R.string.zip_extract));
            actions.add(() -> confirmEntryExtraction(entryPath, item.name));
        } else {
            labels.add(getString(R.string.archive_extract_folder));
            actions.add(() -> chooseExtractionFolder(entryPath + "/"));
            labels.add(getString(R.string.new_tab));
            actions.add(() -> tabs.duplicate(entryPath + "/"));
        }
        labels.add(getString(R.string.select_action));
        actions.add(() -> contents.select(item));
        labels.add(getString(R.string.properties));
        actions.add(() -> showEntryProperties(item));
        if (!item.directory) {
            labels.add(getString(R.string.checksum));
            actions.add(() -> verifyContent(entryPath));
        }
        if (canEdit()) {
            labels.add(getString(R.string.rename));
            actions.add(() -> renameMember(item, entryPath));
            labels.add(getString(R.string.delete));
            actions.add(() -> new CaptureProtection.DialogBuilder(this).setTitle(item.name).setMessage(R.string.zip_edit_delete)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete, (dialog, which) ->
                            chooseEditDestination(new ZipEdit.Change(entryPath, item.directory, null))).show());
        }
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(item.name), labels.toArray(String[]::new),
                (dialog, which) -> actions.get(which).run()).setNegativeButton(R.string.cancel, null).show();
    }

    private void showEntryProperties(Item item) {
        var details = new ItemProperties(this, item.name, item.directory, FileTypes.mime(item.name, null));
        details.add(R.string.property_location, "/" + path);
        String archive = getIntent().getStringExtra("name");
        if (archive != null) details.add(R.string.property_source, archive);
        details.add(R.string.property_unpacked, ItemProperties.size(this, item.size));
        if (item.packed >= 0) details.add(R.string.property_packed, ItemProperties.size(this, item.packed));
        if (item.modified != -1) details.modified(item.modified);
        details.dialog().setPositiveButton(R.string.ok, null).show();
    }

    private void renameMember(Item item, String entryPath) {
        promptMemberName(R.string.rename, R.string.zip_edit_new_name, item.name, name -> {
            if (!name.equals(item.name)) chooseEditDestination(new ZipEdit.Change(entryPath, item.directory, name));
        });
    }

    private void promptMemberName(int title, int hint, String initial, Consumer<String> complete) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(hint);
        input.setText(initial);
        input.setSelectAllOnFocus(true);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        AlertDialog dialog = new CaptureProtection.DialogBuilder(this).setTitle(title).setView(input)
                .setMessage(R.string.zip_edit_choose_folder).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString();
            if (!ZipWriter.validName(name)) {
                input.setError(getString(R.string.zip_bad_name));
                return;
            }
            dialog.dismiss();
            complete.accept(name);
        });
    }

    private void chooseEditDestination(ZipEdit.Change change) {
        chooseEditDestination(new EditRequest(change, "", cancelled -> List.of()));
    }

    private void chooseEditDestination(EditRequest request) {
        if (!canEdit() || extracting || pendingEntry != null || pendingEdit != null || pendingAddFolder != null) return;
        pendingEdit = request;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            startActivityForResult(pick, SAVE_EDIT);
        } catch (RuntimeException failure) {
            pendingEdit = null;
            reportExtraction(R.string.error);
        }
    }

    private void chooseFilesToAdd() {
        pendingAddFolder = path;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(pick, ADD_FILES);
        } catch (RuntimeException failure) {
            pendingAddFolder = null;
            reportExtraction(R.string.error);
        }
    }

    private void addPickedFiles(String folder, Intent data) {
        var selected = new java.util.LinkedHashSet<Uri>();
        if (data.getData() != null) selected.add(data.getData());
        var clips = data.getClipData();
        if (clips != null) {
            if (clips.getItemCount() > ZipExtraction.ENTRY_LIMIT) {
                reportExtraction(R.string.zip_edit_error);
                return;
            }
            for (int i = 0; i < clips.getItemCount(); i++) {
                Uri uri = clips.getItemAt(i).getUri();
                if (uri != null) selected.add(uri);
            }
        }
        if (selected.isEmpty()) return;
        chooseEditDestination(new EditRequest(null, folder, cancelled -> {
            var additions = new ArrayList<ZipEdit.Addition>(selected.size());
            for (Uri uri : selected) {
                if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
                additions.add(archiveAddition(uri));
            }
            return additions;
        }));
    }

    private ZipEdit.Addition archiveAddition(Uri uri) throws IOException {
        var resolver = getContentResolver();
        String[] columns = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        try (var cursor = resolver.query(uri, columns, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) throw new IOException("Missing file metadata");
            int nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            int sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE);
            String name = nameColumn < 0 ? null : cursor.getString(nameColumn);
            if (name == null || !ZipWriter.validName(name)) throw new IOException("Invalid name for selected file");
            long size = sizeColumn < 0 || cursor.isNull(sizeColumn) ? -1 : cursor.getLong(sizeColumn);
            return new ZipEdit.Addition(name, size, () -> resolver.openInputStream(uri));
        }
    }

    private void createMemberFolder() {
        String folder = path;
        promptMemberName(R.string.create, R.string.folder_name, "", name ->
                chooseEditDestination(new EditRequest(null, folder,
                        cancelled -> List.of(new ZipEdit.Addition(name, 0, null)))));
    }

    private void saveEditedArchive(Uri tree, EditRequest request) {
        Uri source = getIntent().getData();
        String archive = getIntent().getStringExtra("name");
        if (archive == null) archive = "Archive";
        String lower = archive.toLowerCase(Locale.ROOT);
        boolean gzip = tar && (lower.endsWith(".tar.gz") || lower.endsWith(".tgz"));
        String extension = gzip ? ".tar.gz" : tar ? ".tar" : rar ? ".rar" : sevenZip ? ".7z"
                : lower.endsWith(".cbz") ? ".cbz" : ".zip";
        String originalExtension = lower.endsWith(".tar.gz") ? ".tar.gz" : FileTypes.extension(archive);
        int dot = lower.endsWith(".tar.gz") ? archive.length() - originalExtension.length() : archive.lastIndexOf('.');
        String base = dot > 0 ? archive.substring(0, dot) : archive;
        String proposedName = getString(R.string.zip_edit_filename, ZipWriter.validName(base) ? base : "Archive", extension);
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        extracting = true;
        var progress = new ConversionProgress(this, R.string.zip_edit_copy, proposedName, "", cancelled);
        executor.execute(() -> {
            Uri output = null;
            int outcome = R.string.zip_edit_saved;
            try {
                List<ZipEdit.Addition> additions = request.additions().load(cancelled::get);
                StreamArchiveEdit.Scan scan = reader -> readStreamArchive(source, cancelled::get, reader);
                var plan = streamed() ? StreamArchiveEdit.plan(scan,
                        new StreamArchiveEdit.Request(request.change(), request.folder(), additions), cancelled::get) : null;
                Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
                Uri created = DocumentsContract.createDocument(getContentResolver(), parent, FileTypes.mime(proposedName, null), proposedName);
                if (created == null || created.equals(source) || (DocumentsContract.isDocumentUri(this, source)
                        && java.util.Objects.equals(created.getAuthority(), source.getAuthority())
                        && DocumentsContract.getDocumentId(created).equals(DocumentsContract.getDocumentId(source)))) {
                    throw new IOException("Could not create a distinct archive copy");
                }
                output = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(created));
                if (sevenZip || rar) {
                    var descriptor = getContentResolver().openFileDescriptor(output, "rw");
                    if (descriptor == null) throw new IOException("Cannot write seekable archive copy");
                    try (var stream = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor)) {
                        var channel = stream.getChannel();
                        channel.truncate(0);
                        if (sevenZip) StreamArchiveEdit.writeSevenZ(channel, scan, plan, cancelled::get);
                        else {
                            var writer = new RarWriter(channel);
                            StreamArchiveEdit.copy(scan, plan, (entry, input) -> writer.put(entry, input, cancelled::get), cancelled::get);
                            writer.finish();
                        }
                    }
                } else try (OutputStream stream = getContentResolver().openOutputStream(output, "w")) {
                    if (stream == null) throw new IOException("Cannot write archive copy");
                    if (tar) StreamArchiveEdit.writeTar(stream, gzip, scan, plan, cancelled::get);
                    else try (var descriptor = getContentResolver().openFileDescriptor(source, "r")) {
                        if (descriptor == null) throw new IOException("No archive descriptor");
                        try (ZipFile zip = new ZipFile(new File("/proc/self/fd/" + descriptor.getFd()))) {
                            var zipPlan = request.change() == null ? ZipEdit.planAdd(zip, request.folder(), additions, cancelled::get)
                                    : ZipEdit.plan(zip, request.change(), cancelled::get);
                            ZipEdit.write(zip, zipPlan, stream, cancelled::get);
                        }
                    }
                }
            } catch (IOException | RuntimeException failure) {
                outcome = cancelled.get() ? R.string.zip_create_cancelled : R.string.zip_edit_error;
                if (output != null) {
                    try {
                        if (!DocumentsContract.deleteDocument(getContentResolver(), output)) outcome = R.string.zip_create_partial;
                    } catch (Exception ignored) {
                        outcome = R.string.zip_create_partial;
                    }
                }
            }
            int message = outcome;
            runOnUiThread(() -> {
                extracting = false;
                if (isFinishing() || isDestroyed()) return;
                progress.dismiss();
                reportExtraction(message);
            });
        });
    }

    private void archiveActions() {
        if (!ready || extracting || pendingEntry != null || pendingEdit != null || pendingAddFolder != null) return;
        var items = new LinkedHashMap<Integer, Runnable>();
        items.put(R.string.zip_extract_all, this::chooseExtractionFolder);
        if (!path.isEmpty()) items.put(R.string.archive_extract_folder, () -> chooseExtractionFolder(path));
        items.put(verifyLabel(), () -> verifyContent(null));
        items.put(R.string.search_recursive, this::chooseArchiveSearch);
        if (canUsePassword()) items.put(R.string.archive_password, this::askArchivePassword);
        if (canAttachZipVolumes()) items.put(R.string.archive_volumes, this::showVolumePrompt);
        if (canEdit()) {
            items.put(R.string.zip_edit_add_files, this::chooseFilesToAdd);
            items.put(R.string.create, this::createMemberFolder);
        }
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.zip_archive_actions), items)
                .setNegativeButton(R.string.cancel, null).show();
    }

    private void chooseArchiveSearch() {
        if (ready && !extracting && pendingEntry == null && pendingEdit == null && pendingAddFolder == null) {
            SearchDialogs.prompt(this, this::searchArchive);
        }
    }

    private void searchArchive(String query) {
        String scope = path;
        var cancel = new android.os.CancellationSignal();
        AlertDialog progress = new CaptureProtection.DialogBuilder(this).setTitle(R.string.search_recursive).setMessage(R.string.loading)
                .setNegativeButton(R.string.cancel, null).create();
        progress.setOnDismissListener(dialog -> cancel.cancel());
        progress.show();
        executor.execute(() -> {
            FolderSearch.Result<Item> found;
            try { found = findMembers(entries, scope, query, cancel::throwIfCanceled); }
            catch (android.os.OperationCanceledException stopped) { return; }
            runOnUiThread(() -> {
                if (cancel.isCanceled() || isDestroyed() || !progress.isShowing()) return;
                progress.dismiss();
                SearchDialogs.showResults(this, found, this::openSearchMember);
            });
        });
    }

    static FolderSearch.Result<Item> findMembers(List<Item> items, String scope, String query, Runnable checkCancelled) {
        var matches = new ArrayList<FolderSearch.Match<Item>>();
        var seen = new java.util.HashSet<String>();
        String needle = query.toLowerCase(Locale.ROOT);
        for (Item item : items) {
            checkCancelled.run();
            if (!item.name.startsWith(scope) || item.name.length() <= scope.length() || item.name.contains("//")) continue;
            int offset = scope.length();
            while (offset < item.name.length()) {
                int slash = item.name.indexOf('/', offset);
                int end = slash >= 0 ? slash : item.name.length();
                String name = item.name.substring(offset, end);
                if (name.toLowerCase(Locale.ROOT).contains(needle)) {
                    boolean directory = slash >= 0 || item.directory;
                    int boundary = slash >= 0 ? end + 1 : end;
                    String id = item.name.substring(0, boundary);
                    if (seen.add(id)) {
                        var result = new Item(name, directory ? -1 : item.size, directory, item.packed, item.modified);
                        var entry = new FolderSearch.Entry<>(id, name, directory, result);
                        var parent = new FolderSearch.Entry<Item>(item.name.substring(0, offset), "", true, null);
                        matches.add(new FolderSearch.Match<>(entry, parent, item.name.substring(scope.length(), boundary)));
                        if (matches.size() == FolderSearch.MAX_MATCHES) return new FolderSearch.Result<>(matches, true, 0);
                    }
                }
                offset = end + 1;
            }
        }
        return new FolderSearch.Result<>(matches, false, 0);
    }

    private void openSearchMember(FolderSearch.Match<Item> match) {
        if (match.entry().directory()) {
            changeFolder(match.entry().id());
            return;
        }
        String[] actions = {getString(R.string.zip_show_file_actions), getString(R.string.zip_show_parent)};
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(match.entry().name()), actions, (dialog, which) -> {
            changeFolder(match.parent().id());
            if (which == 0) entryActions(match.entry().value());
        }).setNegativeButton(R.string.cancel, null).show();
    }

    private void verifyContent(String entryPath) {
        var cancel = new java.util.concurrent.atomic.AtomicBoolean();
        int title = entryPath == null ? verifyLabel() : R.string.checksum;
        AlertDialog progress = new CaptureProtection.DialogBuilder(this).setTitle(title).setMessage(R.string.loading)
                .setNegativeButton(R.string.cancel, null).create();
        progress.setOnDismissListener(dialog -> cancel.set(true));
        progress.show();
        executor.execute(() -> {
            String message;
            try {
                if (streamed()) {
                    Uri uri = getIntent().getData();
                    if (entryPath == null) {
                        int skipped = readStreamArchive(uri, cancel::get, (entry, input) -> {
                            if ((rar || sevenZip) && !entry.directory()) writeStreamData(input, OutputStream.nullOutputStream());
                        });
                        message = skipped > 0 ? getString(R.string.stream_archive_skipped, skipped)
                                : getString(sevenZip ? R.string.sevenz_verified : rar ? R.string.rar_verified : R.string.tar_verified);
                    } else {
                        var digest = java.security.MessageDigest.getInstance("SHA-256");
                        try (var sink = new java.security.DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
                            readStreamFile(uri, entryPath, 1L << 30, cancel::get,
                                    (entry, input) -> writeStreamData(input, sink));
                        }
                        message = java.util.HexFormat.of().formatHex(digest.digest());
                    }
                } else try (var descriptor = getContentResolver().openFileDescriptor(getIntent().getData(), "r")) {
                if (descriptor == null) throw new IOException("Cannot open archive");
                try (var zip = new ZipFile(new File("/proc/self/fd/" + descriptor.getFd()))) {
                    if (entryPath == null) {
                        ZipExtraction.verify(zip, cancel::get, count -> {
                            if (count % 20 == 0) runOnUiThread(() -> {
                                if (progress.isShowing()) progress.setMessage(getString(R.string.zip_verify_progress, count));
                            });
                        });
                        message = getString(R.string.zip_verified);
                    } else {
                        ZipEntry entry = zip.getEntry(entryPath);
                        if (entry == null || entry.isDirectory()) throw new IOException("Missing entry");
                        message = ZipExtraction.sha256(zip, entry, cancel::get);
                    }
                }
                }
            } catch (IOException | java.security.GeneralSecurityException | RuntimeException failure) {
                message = getString(R.string.zip_verify_failed);
            }
            String result = message;
            runOnUiThread(() -> {
                if (!progress.isShowing() || isFinishing() || isDestroyed()) return;
                progress.dismiss();
                new CaptureProtection.DialogBuilder(this).setTitle(title).setMessage(result).setPositiveButton(R.string.ok, null).show();
            });
        });
    }

    private void confirmEntryExtraction(String entryPath, String name) {
        new CaptureProtection.DialogBuilder(this).setTitle(name)
                .setMessage(R.string.zip_extract_description)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.zip_extract, (dialog, which) -> {
                    pendingEntry = entryPath;
                    Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name);
                    try {
                        startActivityForResult(pick, SAVE_ENTRY);
                    } catch (RuntimeException failure) {
                        pendingEntry = null;
                        reportExtraction(R.string.error);
                    }
                }).show();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("entry", pendingEntry);
        state.putString("folder", path);
        state.putString("extraction_scope", pendingExtractionScope);
        state.putStringArrayList("members", new ArrayList<>(pendingMembers));
        state.putParcelableArrayList("volumes", new ArrayList<>(archiveVolumes));
        super.onSaveInstanceState(state);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == OPEN_VOLUMES) {
            if (result == RESULT_OK && data != null) openVolumes(data);
            else if (!ready) finish();
            return;
        }
        if (request == ADD_FILES) {
            String folder = pendingAddFolder;
            pendingAddFolder = null;
            if (folder != null && result == RESULT_OK && data != null) addPickedFiles(folder, data);
            return;
        }
        if (request == SAVE_EDIT) {
            EditRequest edit = pendingEdit;
            pendingEdit = null;
            if (edit != null && result == RESULT_OK && data != null && data.getData() != null) {
                saveEditedArchive(data.getData(), edit);
            }
            return;
        }
        if (request == EXTRACT_ALL) {
            String scope = pendingExtractionScope;
            List<String> members = pendingMembers;
            pendingExtractionScope = null;
            pendingMembers = List.of();
            if (scope != null && result == RESULT_OK && data != null && data.getData() != null) {
                extractTree(data.getData(), scope, members);
            }
            return;
        }
        if (request != SAVE_ENTRY) return;
        String entry = pendingEntry;
        pendingEntry = null;
        if (result != RESULT_OK || entry == null || data == null || data.getData() == null) return;
        Uri destination = data.getData();
        Uri source = getIntent().getData();
        if (destination.equals(source)) {
            reportExtraction(R.string.error);
            return;
        }
        extracting = true;
        var progress = new ConversionProgress(this, R.string.zip_extracting, getIntent().getStringExtra("name"), "", null);
        executor.execute(() -> {
            int message;
            try {
                extract(source, destination, entry);
                message = R.string.zip_extracted;
            } catch (Exception failure) {
                message = R.string.zip_extract_error;
            }
            int outcome = message;
            runOnUiThread(() -> {
                progress.dismiss();
                extracting = false;
                reportExtraction(outcome);
            });
        });
    }

    private void extract(Uri source, Uri destination, String path) throws IOException {
        if (streamed()) {
            readStreamFile(source, path, 1L << 30, () -> false, (entry, input) -> {
                try (OutputStream output = getContentResolver().openOutputStream(destination, "wt")) {
                    if (output == null) throw new IOException("No destination stream");
                    writeStreamData(input, output);
                }
            });
            return;
        }
        try (ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(source, "r")) {
            if (descriptor == null) throw new IOException("No source descriptor");
            try (ZipFile zip = new ZipFile(new File("/proc/self/fd/" + descriptor.getFd()))) {
                ZipEntry entry = findEntry(zip, path);
                if (entry == null || entry.isDirectory() || entry.getSize() < 0
                        || entry.getSize() > 1024L * 1024 * 1024 || !safeName(entry.getName())) {
                    throw new IOException("Unsupported entry");
                }
                try (OutputStream output = getContentResolver().openOutputStream(destination, "wt")) {
                    if (output == null) throw new IOException("No destination stream");
                    ZipExtraction.write(zip, entry, output);
                }
            }
        }
    }

    private static void writeStreamData(java.io.InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        try {
            int length;
            while ((length = input.read(buffer)) > 0) output.write(buffer, 0, length);
        } finally {
            java.util.Arrays.fill(buffer, (byte) 0);
        }
    }

    private static ZipEntry findEntry(ZipFile zip, String path) throws IOException {
        ZipEntry entry = null;
        Enumeration<? extends ZipEntry> all = zip.entries();
        int entries = 0;
        while (all.hasMoreElements()) {
            if (++entries > MAX_ENTRIES) throw new IOException("Too many entries");
            ZipEntry candidate = all.nextElement();
            if (!candidate.getName().equals(path)) continue;
            if (entry != null) throw new IOException("Ambiguous archive entry");
            entry = candidate;
}
        return entry;
    }

    private void previewEntry(String path, String name, ContainerPreview.Kind kind) {
        if (extracting) return;
        extracting = true;
        Uri source = getIntent().getData();
        executor.execute(() -> {
            String text = null;
            android.graphics.Bitmap imageBitmap = null;
            byte[] bytes = null;
            try {
                if (streamed()) {
                    var collected = new byte[1][];
                    try {
                        readStreamFile(source, path, kind.limit, () -> false, (entry, input) -> {
                            collected[0] = input.readNBytes((int) entry.size());
                            if (collected[0].length != entry.size()) throw new IOException("Short archive member");
                        });
                        bytes = collected[0];
                    } catch (IOException failure) {
                        if (collected[0] != null) java.util.Arrays.fill(collected[0], (byte) 0);
                        throw failure;
                    }
                } else try (ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(source, "r")) {
                    if (descriptor == null) throw new IOException("No source descriptor");
                    try (ZipFile zip = new ZipFile(new File("/proc/self/fd/" + descriptor.getFd()))) {
                        ZipEntry entry = findEntry(zip, path);
                        if (entry == null || entry.isDirectory() || entry.getSize() < 0 || entry.getSize() > kind.limit) {
                            throw new IOException("Invalid ZIP entry");
                        }
                        bytes = new byte[(int) entry.getSize()];
                        var destination = java.nio.ByteBuffer.wrap(bytes);
                        ZipExtraction.write(zip, entry, new OutputStream() {
                            @Override public void write(int value) { destination.put((byte) value); }
                            @Override public void write(byte[] data, int offset, int count) {
                                destination.put(data, offset, count);
                            }
                        });
                    }
                }
                if (kind == ContainerPreview.Kind.IMAGE) {
                    imageBitmap = ContainerPreview.decodeImage(bytes, 1600);
                } else {
                    text = TextEncoding.detect(bytes).decode(bytes);
                }            } catch (Exception ignored) {
                // The archive entry may be damaged, inaccessible or use an unsupported encoding.
            } finally {
                if (bytes != null) java.util.Arrays.fill(bytes, (byte) 0);
            }
            String displayed = text;
            android.graphics.Bitmap displayedImage = imageBitmap;
            runOnUiThread(() -> {
                extracting = false;
                if (isFinishing() || isDestroyed()) {
                    if (displayedImage != null) displayedImage.recycle();
                    return;
                }
                AlertDialog.Builder preview = new CaptureProtection.DialogBuilder(this).setTitle(name)
                        .setPositiveButton(R.string.close, null);
                if (displayedImage != null) {
                    var image = new ZoomImageView(this);
                    image.setContentDescription(name);
                    android.widget.FrameLayout wrapper = new android.widget.FrameLayout(this);
                    wrapper.addView(image, new android.widget.FrameLayout.LayoutParams(-1,
                            getResources().getDisplayMetrics().heightPixels / 2));
                    image.setImageBitmap(displayedImage);
                    preview.setView(wrapper);
                } else {
                    String message = displayed == null ? getString(R.string.container_preview_error)
                            : displayed.isEmpty() ? getString(R.string.container_empty_file) : displayed;
                    preview.setMessage(message);
                }
                AlertDialog dialog = preview.create();
                dialog.show();
            });
        });
    }

    private void chooseExtractionFolder() {
        chooseExtractionFolder("");
    }

    private void chooseExtractionFolder(String scope) {
        chooseExtractionFolder(scope, List.of());
    }

    private void chooseExtractionFolder(String scope, List<String> selected) {
        if (!ready || extracting || pendingEntry != null || pendingExtractionScope != null) return;
        int title = !selected.isEmpty() ? R.string.archive_extract_selected : scope.isEmpty() ? R.string.zip_extract_all : R.string.archive_extract_folder;
        int description = !selected.isEmpty() ? R.string.archive_extract_selected_description
                : scope.isEmpty() ? R.string.zip_extract_all_description : R.string.archive_extract_folder_description;
        new CaptureProtection.DialogBuilder(this).setTitle(title)
                .setMessage(description).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, (dialog, which) -> {
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    pendingExtractionScope = scope;
                    pendingMembers = selected;
                    try {
                        startActivityForResult(pick, EXTRACT_ALL);
                    } catch (RuntimeException failure) {
                        pendingExtractionScope = null;
                        pendingMembers = List.of();
                        reportExtraction(R.string.error);
                    }
                }).show();
    }

    private void extractTree(Uri tree, String scope, List<String> members) {
        Uri source = getIntent().getData();
        extracting = true;
        var progress = new ConversionProgress(this, R.string.zip_extracting, getIntent().getStringExtra("name"), "", null);
        executor.execute(() -> {
            boolean completed = false;
            try {
                var selected = java.util.Set.copyOf(members);
                if (streamed()) extractStreamTree(source, tree, scope, selected);
                else extractZipTree(source, tree, scope, selected);
                completed = true;
            } catch (Exception failure) {
                // Completed outputs remain in the folder chosen by the user.
            }
            int message = completed ? (!scope.isEmpty() ? R.string.archive_extract_folder_done
                    : streamed() ? R.string.stream_archive_extracted : R.string.zip_extract_all_done)
                    : R.string.zip_extract_all_error;
            runOnUiThread(() -> {
                progress.dismiss();
                extracting = false;
                reportExtraction(message);
            });
        });
    }

    private void extractZipTree(Uri source, Uri tree, String scope, java.util.Set<String> selected) throws IOException {
        try (ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(source, "r")) {
            if (descriptor == null) throw new IOException("No source descriptor");
            try (ZipFile zip = new ZipFile(new File("/proc/self/fd/" + descriptor.getFd()))) {
                if (zip.size() > ZipExtraction.ENTRY_LIMIT) throw new IOException("ZIP scan limit");
                var plan = ZipExtraction.plan(zip.stream().filter(entry -> selectedMember(entry.getName(), scope, selected)).iterator(), scope, () -> false);
                Uri folder = extractionRoot(tree, scope);
                ArrayList<Uri> created = new ArrayList<>(plan.size());
                for (ZipExtraction.Item item : plan) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                    Uri itemParent = item.parent() < 0 ? folder : created.get(item.parent());
                    Uri output = createExtractionOutput(tree, itemParent, item.name(), item.file() == null);
                    created.add(output);
                    if (item.file() != null) {
                        try (OutputStream stream = getContentResolver().openOutputStream(output, "w")) {
                            if (stream == null) throw new IOException("Cannot write archive output");
                            ZipExtraction.write(zip, item.file(), stream);
                        } catch (IOException | RuntimeException failure) {
                            try { DocumentsContract.deleteDocument(getContentResolver(), output); }
                            catch (Exception ignored) { }
                            throw failure;
                        }
                    }
                }
            }
        }
    }

    private boolean selectedMember(String name, String scope, java.util.Set<String> selected) {
        if (selected.isEmpty() || name.equals(scope)) return true;
        if (!name.startsWith(scope)) return false;
        int slash = name.indexOf('/', scope.length());
        return selected.contains(slash < 0 ? name : name.substring(0, slash + 1));
    }

    private void extractStreamTree(Uri source, Uri tree, String scope, java.util.Set<String> selected) throws IOException {
        ArrayList<ZipEntry> entries = new ArrayList<>();
        readStreamArchive(source, () -> false, (entry, input) -> {
            if (!selectedMember(entry.name(), scope, selected)) return;
            ZipEntry metadata = new ZipEntry(entry.name());
            metadata.setSize(entry.size());
            entries.add(metadata);
        });
        List<ZipExtraction.Item> plan = ZipExtraction.plan(entries.iterator(), scope, () -> false);
        Uri folder = extractionRoot(tree, scope);
        record Destination(Uri parent, String name, long bytes) {}
        var files = new LinkedHashMap<String, Destination>();
        var directories = new ArrayList<Uri>(plan.size());
        for (ZipExtraction.Item item : plan) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
            Uri directory = item.parent() < 0 ? folder : directories.get(item.parent());
            if (item.file() == null) {
                directories.add(createExtractionOutput(tree, directory, item.name(), true));
            } else {
                files.put(item.file().getName(), new Destination(directory, item.name(), item.file().getSize()));
                directories.add(null);
            }
        }
        if (files.isEmpty()) return;
        readStreamArchive(source, () -> false, (entry, input) -> {
            if (entry.directory() || !entry.name().startsWith(scope)) return;
            Destination destination = files.remove(entry.name());
            if (destination == null || destination.bytes() != entry.size()) throw new IOException("Archive changed");
            Uri output = createExtractionOutput(tree, destination.parent(), destination.name(), false);
            try (OutputStream stream = getContentResolver().openOutputStream(output, "w")) {
                if (stream == null) throw new IOException("Cannot write archive output");
                writeStreamData(input, stream);
            } catch (IOException | RuntimeException failure) {
                try { DocumentsContract.deleteDocument(getContentResolver(), output); }
                catch (Exception ignored) {}
                throw failure;
            }
        });
        if (!files.isEmpty()) throw new IOException("Archive changed");
    }

    private Uri extractionRoot(Uri tree, String scope) throws IOException {
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        String fallback = sevenZip ? "7z" : rar ? "RAR" : tar ? "TAR" : "ZIP";
        String name;
        if (scope.isEmpty()) {
            String archive = java.util.Objects.toString(getIntent().getStringExtra("name"), fallback);
            if (streamed()) name = archive.replaceFirst("(?i)\\.(tar(\\.gz)?|tgz|rar|cbr|7z|cb7)$", "");
            else name = archive.toLowerCase(Locale.ROOT).endsWith(".zip")
                    ? archive.substring(0, archive.length() - 4) : archive + " ZIP";
        } else {
            String folder = scope.substring(0, scope.length() - 1);
            name = folder.substring(folder.lastIndexOf('/') + 1);
        }
        return createExtractionOutput(tree, parent, ZipWriter.validName(name) ? name : fallback, true);
    }

    private Uri createExtractionOutput(Uri tree, Uri parent, String name, boolean directory) throws IOException {
        String mime = directory ? DocumentsContract.Document.MIME_TYPE_DIR : "application/octet-stream";
        Uri created = DocumentsContract.createDocument(getContentResolver(), parent, mime, name);
        if (created == null) throw new IOException("Cannot create archive output");
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(created));
    }

    private void reportExtraction(int message) {
        if (!isFinishing() && !isDestroyed()) {
            new CaptureProtection.DialogBuilder(this).setMessage(message).setPositiveButton(R.string.ok, null).show();
        }
    }
    @Override public void onBackPressed(){if(extracting)return;if(path.isEmpty()){super.onBackPressed();return;}String without=path.substring(0,path.length()-1);int slash=without.lastIndexOf('/');changeFolder(slash<0?"":without.substring(0,slash+1));}
    @Override protected void onResume() {
        super.onResume();
        if (contents != null) contents.refreshThumbnails();
    }

    @Override protected void onStop() {
        if (thumbnails != null) thumbnails.clear();
        super.onStop();
    }

    @Override protected void onDestroy(){executor.shutdownNow();if(thumbnails!=null)thumbnails.close();replaceArchivePassword(null);super.onDestroy();}
}





