package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.OperationCanceledException;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Function;

public final class StorageAnalysisActivity extends Activity {
    static final String SESSION = "analysis_session";
    static final String FILE = "analysis_file";
    private static final int PAGE = 80;
    private static final Map<String, Session> SESSIONS = new HashMap<>();
    private static final int[] MODES = {R.string.disk_map, R.string.disk_tree, R.string.disk_largest};
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<DiskAnalysis.Node, Integer> expanded = new IdentityHashMap<>();
    private final Button[] modeButtons = new Button[MODES.length];
    private Appearance.Palette palette;
    private LinearLayout root, content, modes, overview;
    private TextView breadcrumb, sourceTitle, progressText, progressFolder;
    private Button up, refresh, choose;
    private Session session;
    private Target selected;
    private DiskAnalysis.Result result;
    private DiskAnalysis.Result previous;
    private CancellationSignal insight;
    private DiskAnalysis.Node current;
    private CancellationSignal scan, ranking;
    private List<DiskAnalysis.Node> largest;
    private NumberFormat numbers;
    private int mode;
    private int largestFilter;
    private boolean permissionPending;
    private record Capacity(long total, long free) {}
    private Capacity capacity;
    private ListView tree;
    private ArrayAdapter<Row> rows;
    private ConversionProgress deletionProgress;

    record Target(String title, Object root, Function<CancellationSignal, DiskAnalysis.Source> source,
                  String volume, BiConsumer<DiskAnalysis.Node, Boolean> reveal, DeleteTarget delete,
                  DiskAnalysis.FileHash hash) {}
    interface DeleteTarget { void delete(DiskAnalysis.Node node) throws IOException; }
    private record Row(DiskAnalysis.Node item, int depth, boolean more) {}
    private record TreePosition(String folder, Map<String, Integer> open, int row, int offset) {}

    static final class Session {
        final List<Target> targets;
        Runnable action;
        boolean changed;
        Session(List<Target> targets) { this.targets = List.copyOf(targets); }
    }

    static String register(List<Target> source) {
        String id = UUID.randomUUID().toString();
        SESSIONS.put(id, new Session(source));
        return id;
    }

    static Session remove(String token) { return SESSIONS.remove(token); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = SESSIONS.get(getIntent().getStringExtra(SESSION));
        palette = Appearance.palette(this);
        numbers = NumberFormat.getIntegerInstance(getResources().getConfiguration().getLocales().get(0));
        root = column();
        Appearance.backdrop(root, palette, Appearance.effects(this));
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        var toolbar = line();
        toolbar.setBackgroundColor(palette.panel());
        toolbar.addView(icon("←", R.string.close, this::finish));
        var title = label(getText(R.string.disk_analysis), 20, palette.foreground());
        title.setAccessibilityHeading(true);
        toolbar.addView(title, weighted());
        refresh = icon("↻", R.string.refresh,
                () -> { if (selected != null) start(selected, current == null ? null : treePosition()); });
        refresh.setEnabled(false);
        toolbar.addView(refresh);
        toolbar.addView(icon("⋮", R.string.folder_actions, this::analysisActions));
        root.addView(toolbar);
        var header = column();
        header.setPaddingRelative(dp(12), dp(8), dp(12), dp(4));
        sourceTitle = label(getText(R.string.storage), 16, palette.foreground());
        choose = button(getText(R.string.disk_source), this::chooseSource);
        var source = line();
        source.addView(sourceTitle, weighted());
        source.addView(choose);
        header.addView(source);
        overview = column();
        header.addView(overview);
        var location = line();
        up = icon("←", R.string.back, this::up);
        location.addView(up);
        breadcrumb = label("", 14, palette.accent());
        breadcrumb.setSingleLine(true);
        breadcrumb.setEllipsize(TextUtils.TruncateAt.START);
        breadcrumb.setMinHeight(dp(48));
        breadcrumb.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        breadcrumb.setFocusable(true);
        breadcrumb.setOnClickListener(view -> chooseAncestor());
        location.addView(breadcrumb, weighted());
        header.addView(location);
        modes = line();
        for (int i = 0; i < MODES.length; i++) {
            int index = i;
            var control = button(getText(MODES[i]), () -> switchMode(index));
            control.setPaddingRelative(dp(4), dp(4), dp(4), dp(4));
            control.setMaxLines(2);
            control.setMinHeight(dp(48));
            modeButtons[i] = control;
            modes.addView(control, weighted());
        }
        header.addView(modes);
        root.addView(header);
        content = column();
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        root.requestApplyInsets();
        resetResults();
        chooseSource();
    }

    private void chooseSource() {
        var labels = new ArrayList<String>();
        var actions = new ArrayList<Runnable>();
        labels.add(getString(R.string.internal_storage));
        actions.add(() -> chooseLocal("primary", getString(R.string.internal_storage)));
        for (var volume : StorageVolumes.removable(this)) {
            if (!volume.mounted() || volume.id() == null || volume.directory() == null) continue;
            labels.add(volume.name());
            actions.add(() -> chooseLocal(volume.id(), volume.name()));
        }
        if (session != null) for (Target target : session.targets) {
            labels.add(target.title());
            actions.add(() -> start(target));
        }
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.disk_source), labels.toArray(String[]::new),
                (dialog, which) -> actions.get(which).run()).setNegativeButton(R.string.cancel, null).show();
    }

    private void chooseLocal(String volume, String title) {
        if (!Environment.isExternalStorageManager()) {
            new CaptureProtection.DialogBuilder(this).setTitle(R.string.storage_permission_title).setMessage(R.string.storage_permission_message)
                    .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, (dialog, which) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:" + getPackageName())));
                            permissionPending = true;
                        } catch (RuntimeException unavailable) { error(); }
                    }).show();
            return;
        }
        int[] options = {R.string.disk_whole, R.string.folder};
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(title), options, (dialog, which) -> {
            if (which == 0) {
                startLocal(volume, volume, title);
                return;
            }
            Uri treeUri = DocumentsContract.buildTreeDocumentUri(LocalDocumentsProvider.AUTHORITY, volume);
            new LocalFolderPicker(this, worker, treeUri, title, (id, name) -> startLocal(volume, id, name)).show();
        }).setNegativeButton(R.string.cancel, null).show();
    }

    private void startLocal(String volume, String id, String name) {
        String relative = id.equals(volume) ? "" : id.substring(volume.length() + 1);
        start(new Target(name, relative, signal -> {
            var location = StorageVolumes.root(this, volume);
            if (location != null) return DiskAnalysis.local(location.toPath());
            return (folder, accept) -> { throw new IOException("Storage unavailable"); };
        }, volume, (node, openFile) -> {
            DiskAnalysis.Node folder = node.directory ? node : node.parent;
            String path = (String) folder.key;
            String folderId = path.isEmpty() ? volume : volume + ":" + path;
            Uri treeUri = DocumentsContract.buildTreeDocumentUri(LocalDocumentsProvider.AUTHORITY, volume);
            Uri folderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, folderId);
            Uri fileUri = openFile ? DocumentsContract.buildDocumentUriUsingTree(treeUri,
                    volume + ":" + (path.isEmpty() ? "" : path + "/") + node.name) : null;
            returnResult(folderUri, fileUri);
        }, node -> {
            var location = StorageVolumes.root(this, volume);
            if (location == null) throw new IOException("Storage unavailable");
            String path = (String) node.parent.key;
            DiskAnalysis.deleteLocal(location.toPath(), path.isEmpty() ? node.name : path + "/" + node.name,
                    node.directory, () -> {
                        if (Thread.currentThread().isInterrupted()) throw new OperationCanceledException();
                    });
        }, (node, check) -> {
            var storage = StorageVolumes.root(this, volume);
            if (storage == null) throw new IOException("Storage unavailable");
            var base = storage.toPath().toRealPath();
            var file = base.resolve((String) node.parent.key).resolve(node.name).normalize();
            if (!file.startsWith(base) || !file.equals(file.toRealPath())) throw new IOException("File changed");
            return DiskAnalysis.digest(java.nio.file.Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS),
                    node.bytes, check);
        }));
    }

    static Target documents(android.content.ContentResolver resolver, Uri root, String name,
                            BiConsumer<Uri, Uri> reveal) {
        String rootId = DocumentsContract.getDocumentId(root);
        return new Target(name, rootId, cancel -> (folder, accept) -> {
            var children = DocumentsContract.buildChildDocumentsUriUsingTree(root, (String) folder);
            String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE};
            try (var cursor = resolver.query(children, columns, null, null, null, cancel)) {
                if (cursor == null) throw new IOException("Folder unavailable");
                boolean complete = true;
                while (cursor.moveToNext()) {
                    cancel.throwIfCanceled();
                    String id = cursor.getString(0), title = cursor.getString(1), mime = cursor.getString(2);
                    if (id == null || title == null || mime == null) { complete = false; continue; }
                    boolean directory = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                    if (!accept.test(new DiskAnalysis.Item(id, title, directory, cursor.isNull(3) ? -1 : cursor.getLong(3)))) break;
                }
                return complete;
            } catch (RuntimeException unavailable) {
                cancel.throwIfCanceled();
                throw new IOException(unavailable);
            }
        }, null, (node, openFile) -> {
            DiskAnalysis.Node folder = node.directory ? node : node.parent;
            reveal.accept(DocumentsContract.buildDocumentUriUsingTree(root, (String) folder.key), openFile
                    ? DocumentsContract.buildDocumentUriUsingTree(root, (String) node.key) : null);
        }, node -> {
            Uri item = DocumentsContract.buildDocumentUriUsingTree(root, (String) node.key);
            try (var cursor = resolver.query(item, new String[]{DocumentsContract.Document.COLUMN_FLAGS,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (cursor == null || !cursor.moveToFirst()
                        || (cursor.getInt(0) & DocumentsContract.Document.FLAG_SUPPORTS_DELETE) == 0
                        || node.directory != DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(1))
                        || !node.name.equals(cursor.getString(2))) {
                    throw new IOException("The item changed or cannot be deleted");
                }
            }
            if (!DocumentsContract.deleteDocument(resolver, item)) throw new IOException("Could not delete item");
        }, (node, check) -> DiskAnalysis.digest(resolver.openInputStream(
                DocumentsContract.buildDocumentUriUsingTree(root, (String) node.key)), node.bytes, check));
    }

    private void start(Target target) {
        start(target, null);
    }

    private void start(Target target, TreePosition position) {
        cancel();
        if (selected != target) previous = null;
        else if (result != null) previous = result;
        selected = target;
        sourceTitle.setText(target.title());
        refresh.setEnabled(true);
        resetResults();
        var signal = new CancellationSignal();
        scan = signal;
        showProgress(true);
        worker.execute(() -> {
            try {
                Capacity volume = describeVolume(target.volume());
                var found = DiskAnalysis.scan(target.root(), target.title(), target.source().apply(signal), DiskAnalysis.MAX_ENTRIES,
                        signal::throwIfCanceled, event -> runOnUiThread(() -> {
                            if (scan != signal || signal.isCanceled()) return;
                            progressText.setText(getString(R.string.disk_scanned) + " · "
                                    + numbers.format(event.entries()) + " · " + size(event.bytes()));
                            progressFolder.setText(event.folder());
                        }));
                runOnUiThread(() -> {
                    if (scan != signal || signal.isCanceled() || isFinishing() || isDestroyed()) return;
                    scan = null;
                    capacity = volume;
                    result = found;
                    showFolder(findFolder(found.root(), position == null ? "" : position.folder()));
                    if (position != null && mode == 1) restoreTree(position);
                });
            } catch (OperationCanceledException stopped) {
                // The next request or screen already owns the UI.
            }
        });
    }

    private void analysisActions() {
        if (current == null || insight != null || deletionProgress != null) return;
        var actions = new java.util.LinkedHashMap<Integer, Runnable>();
        actions.put(R.string.sort_type, () -> analyze(false));
        if (selected.hash() != null) actions.put(R.string.disk_duplicates, () -> analyze(true));
        if (previous != null) actions.put(R.string.disk_compare, this::compareScans);
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.disk_analysis), actions)
                .setNegativeButton(R.string.cancel, null).show();
    }

    private void compareScans() {
        var before = findFolder(previous.root(), current.relativePath());
        boolean existed = before.relativePath().equals(current.relativePath());
        long delta = current.bytes - (existed ? before.bytes : 0);
        var info = new ItemProperties(this, current.name, true, null);
        info.add(R.string.disk_compare, (delta > 0 ? "+" : delta < 0 ? "−" : "") + size(Math.abs(delta)));
        info.folder(new FolderSizes.Result(current.bytes, result.limited() || current.skipped > 0
                ? FolderSizes.State.PARTIAL : FolderSizes.State.EXACT, current.files, current.folders));
        if (!existed || previous.limited() || !previous.readable() || before.skipped > 0
                || result.limited() || !result.readable() || current.skipped > 0) {
            info.add(R.string.sort_size, getString(R.string.search_partial));
        }
        info.dialog().setPositiveButton(R.string.close, null).show();
    }

    private void analyze(boolean duplicates) {
        var folder = current;
        var source = selected;
        var signal = new CancellationSignal();
        insight = signal;
        int title = duplicates ? R.string.disk_duplicates : R.string.sort_type;
        var wait = new CaptureProtection.DialogBuilder(this).setTitle(title).setMessage(R.string.loading)
                .setNegativeButton(R.string.cancel, null).create();
        wait.setOnDismissListener(dialog -> { signal.cancel(); if (insight == signal) insight = null; });
        wait.show();
        worker.execute(() -> {
            try {
                if (duplicates) {
                    var found = DiskAnalysis.duplicates(folder, 1L << 30, source.hash(), signal::throwIfCanceled);
                    runOnUiThread(() -> finishInsight(signal, wait, () -> showDuplicates(found)));
                } else {
                    long[] bytes = new long[6];
                    long[] counts = new long[6];
                    for (var item : DiskAnalysis.files(folder, signal::throwIfCanceled)) {
                        String mime = FileTypes.mime(item.name, null);
                        for (int type = 2; type <= 5; type++) {
                            if (!FileViewOptions.matches(type, false, mime)) continue;
                            bytes[type] += Math.min(Long.MAX_VALUE - bytes[type], item.bytes);
                            counts[type]++;
                            break;
                        }
                    }
                    runOnUiThread(() -> finishInsight(signal, wait, () -> showTypes(folder, bytes, counts)));
                }
            } catch (OperationCanceledException stopped) { /* Dialog dismissed. */ }
        });
    }

    private void finishInsight(CancellationSignal signal, AlertDialog wait, Runnable show) {
        if (insight != signal || signal.isCanceled() || isFinishing() || isDestroyed()) return;
        insight = null;
        wait.dismiss();
        show.run();
    }

    private void showTypes(DiskAnalysis.Node folder, long[] bytes, long[] counts) {
        var labels = new String[4];
        for (int i = 2; i <= 5; i++) labels[i - 2] = getString(FileViewOptions.filterLabel(i)) + "\n"
                + size(bytes[i]) + " · " + numbers.format(counts[i]);
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.sort_type), labels, (dialog, which) -> {
            largestFilter = which + 2;
            mode = 2;
            showFolder(folder);
        }).setNegativeButton(R.string.close, null).show();
    }

    private void showDuplicates(DiskAnalysis.Duplicates found) {
        showDuplicates(found, 0);
    }

    private void showDuplicates(DiskAnalysis.Duplicates found, int offset) {
        var groups = found.groups();
        var builder = new CaptureProtection.DialogBuilder(this).setTitle(R.string.disk_duplicates).setNegativeButton(R.string.close, null);
        if (groups.isEmpty()) {
            builder.setMessage(found.partial() ? R.string.search_partial : R.string.no_matches).show();
            return;
        }
        String[] labels = groups.stream().skip(offset).limit(100).map(group -> group.get(0).name + "\n"
                + size(group.get(0).bytes) + " × " + numbers.format(group.size())).toArray(String[]::new);
        if (offset > 0) builder.setNeutralButton(R.string.pdf_previous, (d, i) -> showDuplicates(found, offset - 100));
        if (offset + labels.length < groups.size()) builder.setPositiveButton(R.string.pdf_next,
                (d, i) -> showDuplicates(found, offset + 100));
        if (found.partial()) builder.setTitle(getString(R.string.disk_duplicates)
                + " · " + getString(R.string.search_partial));
        UiControls.menu(builder, labels, (dialog, which) -> {
            var group = groups.get(offset + which);
            var paths = group.stream().map(DiskAnalysis.Node::relativePath).toArray(String[]::new);
            var members = UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.disk_duplicates), paths,
                    (items, index) -> details(group.get(index))).setNegativeButton(R.string.close, null);
            if (selected.delete() != null && selected.hash() != null) {
                members.setNeutralButton(R.string.delete, (items, index) -> chooseCopies(group, paths));
            }
            members.show();
        }).show();
    }

    private String copySize(long bytes, int count) {
        long total = count == 0 ? 0 : bytes > Long.MAX_VALUE / count ? Long.MAX_VALUE : bytes * count;
        return getString(R.string.disk_copy_size, size(total));
    }

    private void chooseCopies(List<DiskAnalysis.Node> group, String[] paths) {
        if (deletionProgress != null || current == null) return;
        var checked = new boolean[group.size()];
        int[] count = {0};
        var dialog = new CaptureProtection.DialogBuilder(this).setTitle(copySize(group.get(0).bytes, 0))
                .setMultiChoiceItems(paths, checked, (window, index, selected) -> {
                    checked[index] = selected;
                    count[0] += selected ? 1 : -1;
                    var chooser = (AlertDialog) window;
                    chooser.setTitle(copySize(group.get(0).bytes, count[0]));
                    chooser.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(count[0] > 0 && count[0] < group.size());
                }).setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.delete, (window, which) -> {
                    var remove = new ArrayList<DiskAnalysis.Node>();
                    DiskAnalysis.Node keep = null;
                    for (int i = 0; i < checked.length; i++) {
                        if (checked[i]) remove.add(group.get(i));
                        else if (keep == null) keep = group.get(i);
                    }
                    if (keep == null || remove.isEmpty()) return;
                    var retained = keep;
                    var target = selected;
                    new CaptureProtection.DialogBuilder(this).setTitle(copySize(retained.bytes, remove.size()))
                            .setMessage(getString(R.string.delete_batch_confirm, remove.size()))
                            .setNegativeButton(R.string.cancel, null)
                            .setPositiveButton(R.string.delete, (confirm, button) -> deleteCopies(target, retained, remove)).show();
                }).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    }

    private void deleteCopies(Target target, DiskAnalysis.Node keep, List<DiskAnalysis.Node> remove) {
        if (selected != target || current == null || deletionProgress != null) return;
        TreePosition position = treePosition();
        choose.setEnabled(false);
        refresh.setEnabled(false);
        deletionProgress = new ConversionProgress(this, R.string.delete, keep.name, "", null);
        if (session != null) session.changed = true;
        worker.execute(() -> {
            int count = DiskAnalysis.deleteCopies(keep, remove, target.hash(), target.delete()::delete, () -> {
                if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            });
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                deletionProgress.dismiss();
                deletionProgress = null;
                choose.setEnabled(true);
                start(target, position);
                new CaptureProtection.DialogBuilder(this).setMessage(
                        getString(R.string.delete_batch_result, count, remove.size() - count))
                        .setPositiveButton(R.string.ok, null).show();
            });
        });
    }

    private static DiskAnalysis.Node findFolder(DiskAnalysis.Node root, String path) {
        var folder = root;
        if (path.isEmpty()) return folder;
        for (String name : path.split("/")) {
            var next = folder.children.stream().filter(item -> item.directory && item.name.equals(name)).findFirst();
            if (next.isEmpty()) break;
            folder = next.get();
        }
        return folder;
    }

    private TreePosition treePosition() {
        var open = new HashMap<String, Integer>();
        if (mode == 1) expanded.forEach((folder, limit) -> open.put(folder.relativePath(), limit));
        int row = mode == 1 && tree != null ? tree.getFirstVisiblePosition() : 0;
        int offset = mode == 1 && tree != null && tree.getChildCount() > 0 ? tree.getChildAt(0).getTop() - tree.getPaddingTop() : 0;
        return new TreePosition(current.relativePath(), open, row, offset);
    }

    private void restoreTree(TreePosition position) {
        if (rows == null || current.children.isEmpty() || !current.relativePath().equals(position.folder())) return;
        position.open().forEach((path, limit) -> {
            var folder = findFolder(result.root(), path);
            if (folder.relativePath().equals(path)) expanded.put(folder, limit);
        });
        updateRows();
        if (rows.getCount() > 0) tree.setSelectionFromTop(Math.min(position.row(), rows.getCount() - 1), position.offset());
    }

    private Capacity describeVolume(String id) {
        if (id == null) return null;
        try {
            var location = StorageVolumes.root(this, id);
            if (location == null) return null;
            var stat = new StatFs(location.getPath());
            return new Capacity(stat.getTotalBytes(), stat.getFreeBytes());
        } catch (RuntimeException unavailable) { return null; }
    }

    private void showProgress(boolean scanning) {
        content.removeAllViews();
        var card = card();
        card.addView(label(getText(R.string.loading), 17, palette.foreground()));
        var meter = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        meter.setIndeterminate(true);
        meter.setContentDescription(getString(R.string.loading));
        meter.setIndeterminateTintList(ColorStateList.valueOf(palette.accent()));
        card.addView(meter, new LinearLayout.LayoutParams(-1, dp(12)));
        progressText = label("", 14, palette.accent());
        card.addView(progressText);
        progressFolder = label("", 13, palette.muted());
        progressFolder.setSingleLine();
        progressFolder.setEllipsize(TextUtils.TruncateAt.START);
        card.addView(progressFolder);
        if (scanning) card.addView(button(getText(R.string.cancel), () -> { cancel(); resetResults(); }));
        addCard(content, card);
        card.announceForAccessibility(getText(R.string.loading));
    }

    private void resetResults() {
        overview.removeAllViews();
        content.removeAllViews();
        current = null;
        result = null;
        largest = null;
        expanded.clear();
        breadcrumb.setText("");
        breadcrumb.setEnabled(false);
        up.setVisibility(View.GONE);
        modes.setVisibility(View.GONE);
        if (selected == null) content.addView(label(getText(R.string.disk_analysis_note), 15, palette.muted()));
    }

    private void showFolder(DiskAnalysis.Node folder) {
        if (ranking != null) { ranking.cancel(); ranking = null; }
        current = folder;
        largest = null;
        expanded.clear();
        expanded.put(folder, PAGE);
        up.setVisibility(folder.parent == null ? View.GONE : View.VISIBLE);
        breadcrumb.setText(folder.parent == null ? folder.name : folder.relativePath());
        breadcrumb.setEnabled(folder.parent != null);
        overview.removeAllViews();
        var summary = card();
        var resultSize = label(size(folder.bytes), 25, palette.foreground());
        resultSize.setAccessibilityHeading(true);
        resultSize.setContentDescription(getString(R.string.sort_size) + " · " + size(folder.bytes));
        summary.addView(resultSize);
        summary.addView(label(getString(R.string.property_file_count) + " · " + numbers.format(folder.files) + "    "
                + getString(R.string.property_folder_count) + " · " + numbers.format(folder.folders), 13, palette.muted()));
        if (capacity != null && capacity.total() > 0 && folder.parent == null) {
            long used = Math.max(0, capacity.total() - capacity.free());
            var storage = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            storage.setMax(1000);
            storage.setProgress((int) Math.round(Math.min(1, (double) used / capacity.total()) * 1000));
            storage.setProgressTintList(ColorStateList.valueOf(palette.accent()));
            storage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            summary.addView(storage, new LinearLayout.LayoutParams(-1, dp(10)));
            summary.addView(label(getString(R.string.storage_summary, size(capacity.total()),
                    size(capacity.free()), size(used)), 13, palette.muted()));
        }
        if (folder.skipped > 0 || result.limited() || !result.readable()) {
            int message = !result.readable() ? R.string.error : result.limited() ? R.string.size_scan_limit : R.string.search_partial;
            summary.addView(label(getText(message), 13, palette.accent()));
        }
        addCard(overview, summary);
        modes.setVisibility(View.VISIBLE);
        switchMode(mode);
    }

    private void chooseAncestor() {
        if (current == null || current.parent == null) return;
        var parents = new ArrayList<DiskAnalysis.Node>();
        for (var parent = current.parent; parent != null; parent = parent.parent) parents.add(parent);
        var labels = parents.stream().map(folder -> folder.parent == null ? folder.name : folder.relativePath())
                .toArray(String[]::new);
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.property_location), labels,
                (dialog, which) -> showFolder(parents.get(which))).setNegativeButton(R.string.cancel, null).show();
    }

    private void switchMode(int next) {
        mode = next;
        if (ranking != null && mode != 2) { ranking.cancel(); ranking = null; }
        for (int i = 0; i < MODES.length; i++) {
            Button button = modeButtons[i];
            button.setSelected(i == mode);
            button.setTextColor(i == mode ? palette.accent() : palette.foreground());
            button.setBackground(UiControls.background(this, i == mode ? palette.panel() : Color.TRANSPARENT, palette.accent()));
        }
        content.removeAllViews();
        if (current == null) return;
        if (current.children.isEmpty()) {
            content.addView(label(getText(result.readable() ? R.string.no_items : R.string.error), 15, palette.muted()));
        } else if (mode == 0) {
            showMap();
        } else if (mode == 1 || largest != null) {
            showList();
        } else if (ranking == null) {
            var signal = new CancellationSignal();
            ranking = signal;
            var folder = current;
            int filter = largestFilter;
            showProgress(false);
            worker.execute(() -> {
                try {
                    var list = DiskAnalysis.largest(folder, 100, file -> FileViewOptions.matches(filter, false,
                            filter >= 2 ? FileTypes.mime(file.name, null) : null), signal::throwIfCanceled);
                    runOnUiThread(() -> {
                        if (ranking != signal || signal.isCanceled() || isDestroyed()) return;
                        ranking = null;
                        largest = list;
                        switchMode(2);
                    });
                } catch (OperationCanceledException stopped) { }
            });
        } else showProgress(false);
    }

    private void showMap() {
        var scroll = new ScrollView(this);
        var page = column();
        page.setPaddingRelative(dp(12), dp(8), dp(12), dp(12));
        if (current.bytes > 0) {
            int mapHeight = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    ? 240 : 320;
            page.addView(new MapPanel(current), new LinearLayout.LayoutParams(-1, dp(mapHeight)));
            addMapEntries(page, current);
        }
        var openFolder = button(getText(R.string.disk_open_in_manager), () -> reveal(current, false));
        var action = new LinearLayout.LayoutParams(-1, -2);
        action.topMargin = dp(8);
        page.addView(openFolder, action);
        scroll.addView(page);
        content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void addMapEntries(LinearLayout page, DiskAnalysis.Node folder) {
        var percent = NumberFormat.getPercentInstance(getResources().getConfiguration().getLocales().get(0));
        percent.setMaximumFractionDigits(1);
        for (int i = 0; i < Math.min(5, folder.children.size()); i++) {
            var item = folder.children.get(i);
            if (item.bytes <= 0) break;
            var entry = button(item.name + "\n" + size(item.bytes) + " · "
                    + percent.format(Math.min(1, item.bytes / (double) folder.bytes)),
                    () -> { if (item.directory) showFolder(item); else details(item); });
            entry.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            entry.setMinHeight(dp(52));
            var slot = new LinearLayout.LayoutParams(-1, -2);
            slot.topMargin = dp(6);
            page.addView(entry, slot);
        }
    }

    private void showList() {
        if (mode == 2) {
            var filter = button(getText(R.string.filter_label), () -> FileViewOptions.fileFilter(
                    this, palette, true, largestFilter, selectedFilter -> {
                        if (largestFilter == selectedFilter) return;
                        largestFilter = selectedFilter;
                        largest = null;
                        switchMode(2);
                    }));
            filter.setText(getString(R.string.filter_label) + " · " + getString(FileViewOptions.filterLabel(largestFilter)));
            content.addView(filter, new LinearLayout.LayoutParams(-1, -2));
            if (largest.isEmpty()) {
                content.addView(label(getText(R.string.no_matches), 15, palette.muted()));
                return;
            }
        }
        tree = new ListView(this);
        tree.setDivider(null);
        tree.setItemsCanFocus(true);
        rows = new ArrayAdapter<Row>(this, android.R.layout.simple_list_item_1, new ArrayList<>()) {
            @Override public View getView(int position, View old, ViewGroup parent) {
                Row row = getItem(position);
                var entry = row.item();
                var holder = old instanceof EntryRow cached ? cached : new EntryRow();
                holder.bind(row, entry);
                return holder;
            }
        };
        tree.setAdapter(rows);
        content.addView(tree, new LinearLayout.LayoutParams(-1, 0, 1));
        updateRows();
    }

    private void updateRows() {
        var items = new ArrayList<Row>();
        if (mode == 1) append(items, current, 0);
        else for (var item : largest) items.add(new Row(item, 0, false));
        rows.setNotifyOnChange(false);
        rows.clear();
        rows.addAll(items);
        rows.notifyDataSetChanged();
        if (items.isEmpty()) tree.setContentDescription(getString(R.string.no_matches));
    }

    private void append(List<Row> out, DiskAnalysis.Node folder, int depth) {
        int limit = Math.min(expanded.getOrDefault(folder, 0), folder.children.size());
        for (int i = 0; i < limit; i++) {
            var item = folder.children.get(i);
            out.add(new Row(item, depth, false));
            if (expanded.containsKey(item)) append(out, item, depth + 1);
        }
        if (limit < folder.children.size()) out.add(new Row(folder, depth, true));
    }

    private final class EntryRow extends LinearLayout {
        private final LinearLayout description = column();
        private final TextView title = label("", 15, palette.foreground());
        private final TextView subtitle = label("", 12, palette.muted());
        private final TextView bytes = label("", 13, palette.accent());
        private final Button detail = icon("⋮", R.string.properties, () -> {});

        EntryRow() {
            super(StorageAnalysisActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            description.setMinimumHeight(dp(52));
            description.setGravity(Gravity.CENTER_VERTICAL);
            description.addView(title);
            description.addView(subtitle);
            description.setBackground(UiControls.background(StorageAnalysisActivity.this, palette.panel(), palette.accent()));
            description.setFocusable(true);
            addView(description, weighted());
            bytes.setPaddingRelative(dp(8), 0, dp(4), 0);
            addView(bytes);
            addView(detail);
        }

        void bind(Row row, DiskAnalysis.Node entry) {
            boolean open = expanded.containsKey(entry);
            setPaddingRelative(dp(12 + Math.min(6, row.depth()) * 12), dp(2), dp(6), dp(2));
            title.setText(row.more() ? getText(R.string.disk_more) : entry.name);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            int symbol = row.more() ? R.drawable.ic_ui_more : entry.directory
                    ? (open ? R.drawable.ic_ui_folder : R.drawable.ic_ui_next) : R.drawable.ic_ui_file;
            title.setCompoundDrawablesRelativeWithIntrinsicBounds(symbol, 0, 0, 0);
            title.setCompoundDrawableTintList(ColorStateList.valueOf(palette.accent()));
            title.setCompoundDrawablePadding(dp(6));
            subtitle.setVisibility(mode == 2 ? View.VISIBLE : View.GONE);
            subtitle.setText(entry.parent == null || entry.parent == current ? current.name : entry.parent.relativePath());
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.START);
            bytes.setText(row.more() ? "" : size(entry.bytes));
            detail.setVisibility(row.more() ? View.INVISIBLE : View.VISIBLE);
            detail.setContentDescription(getString(R.string.item_actions, entry.name));
            detail.setOnClickListener(view -> details(entry));
            String descriptionText = row.more() ? getString(R.string.disk_more) : entry.name + " · "
                    + size(entry.bytes) + (mode == 2 ? " · " + subtitle.getText() : "");
            description.setContentDescription(descriptionText);
            description.setStateDescription(!row.more() && entry.directory
                    ? getString(open ? R.string.disk_expanded : R.string.disk_collapsed) : null);
            description.setOnClickListener(view -> {
                if (row.more()) {
                    expanded.merge(entry, PAGE, Integer::sum);
                    updateRows();
                } else if (entry.directory) {
                    if (open) expanded.remove(entry);
                    else expanded.put(entry, PAGE);
                    updateRows();
                } else details(entry);
            });
            description.setOnLongClickListener(row.more() ? null : view -> { details(entry); return true; });
            description.setLongClickable(!row.more());
            title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            subtitle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            bytes.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }

    private final class MapPanel extends ViewGroup {
        private final ArrayList<Long> weights = new ArrayList<>();
        private List<DiskTreemap.Cell> layout = List.of();

        MapPanel(DiskAnalysis.Node folder) {
            super(StorageAnalysisActivity.this);
            var frame = new android.graphics.drawable.GradientDrawable();
            frame.setColor(palette.background());
            frame.setCornerRadius(dp(16));
            frame.setStroke(dp(1), Appearance.blend(palette.panel(), palette.muted(), 20));
            setBackground(frame);
            setPadding(dp(5), dp(5), dp(5), dp(5));
            long remaining = folder.bytes;
            for (var entry : folder.children) {
                if (entry.bytes <= 0 || weights.size() == 32) break;
                if (entry.bytes < folder.bytes / 150 && !weights.isEmpty()) break;
                remaining = Math.max(0, remaining - entry.bytes);
                tile(entry.name, entry.bytes, color(entry), () -> {
                    if (entry.directory) showFolder(entry);
                    else details(entry);
                });
            }
            if (remaining > 0) tile(getString(R.string.disk_more), remaining, palette.panel(), () -> switchMode(1));
        }

        private void tile(String name, long bytes, int fill, Runnable action) {
            weights.add(bytes);
            addView(new MapTile(name, size(bytes), fill, action), new ViewGroup.LayoutParams(0, 0));
        }

        private int color(DiskAnalysis.Node entry) {
            int[] swatches = {0xff3a9fac, 0xff648ed8, 0xff8a70bc, 0xffc18442, 0xff5d9a63};
            int tone = entry.directory ? palette.accent() : swatches[Math.floorMod(FileTypes.extension(entry.name).hashCode(), swatches.length)];
            return Appearance.blend(palette.tile(), tone, palette.light() ? 18 : 28);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
            setMeasuredDimension(width, height);
            layout = DiskTreemap.layout(weights, width - getPaddingLeft() - getPaddingRight(),
                    height - getPaddingTop() - getPaddingBottom());
            for (int i = 0; i < getChildCount(); i++) {
                var child = (MapTile) getChildAt(i);
                var box = layout.size() > i ? layout.get(i) : new DiskTreemap.Cell(0, 0, 0, 0);
                int w = Math.max(0, Math.round((float) (box.x() + box.width())) - Math.round((float) box.x()) - 2 * dp(1));
                int h = Math.max(0, Math.round((float) (box.y() + box.height())) - Math.round((float) box.y()) - 2 * dp(1));
                child.setVisibility(w == 0 || h == 0 ? View.INVISIBLE : View.VISIBLE);
                child.fit(w, h);
                child.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            for (int i = 0; i < layout.size(); i++) {
                var child = getChildAt(i);
                var box = layout.get(i);
                int x = getPaddingLeft() + Math.round((float) box.x()) + dp(1);
                int y = getPaddingTop() + Math.round((float) box.y()) + dp(1);
                if (getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) x = getWidth() - x - child.getMeasuredWidth();
                child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
            }
        }
    }

    private final class MapTile extends LinearLayout {
        private final TextView name, size;

        MapTile(String title, String measure, int fill, Runnable action) {
            super(StorageAnalysisActivity.this);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setFocusable(true);
            setContentDescription(title + " · " + measure);
            setBackground(UiControls.background(StorageAnalysisActivity.this, fill, palette.accent()));
            setOnClickListener(view -> action.run());
            name = label(title, 13, palette.foreground());
            name.setTypeface(null, Typeface.BOLD);
            size = label(measure, 12, palette.foreground());
            for (TextView text : new TextView[]{name, size}) {
                text.setPadding(0, 0, 0, 0);
                text.setSingleLine(true);
                text.setEllipsize(TextUtils.TruncateAt.END);
                text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                addView(text);
            }
        }

        void fit(int width, int height) {
            int padding = width >= dp(100) ? dp(9) : dp(5);
            setPaddingRelative(padding, 0, padding, 0);
            boolean twoLines = width >= dp(84) && height >= name.getLineHeight() + size.getLineHeight() + dp(6);
            name.setVisibility(twoLines ? View.VISIBLE : View.GONE);
            size.setVisibility(width >= dp(49) && height >= size.getLineHeight() + dp(4) ? View.VISIBLE : View.GONE);
        }
    }

    private void details(DiskAnalysis.Node entry) {
        int[] actions = entry.directory ? new int[]{R.string.disk_map, R.string.disk_open_in_manager, R.string.delete}
                : new int[]{R.string.container_open_file, R.string.disk_open_in_manager, R.string.delete};
        var panel = new ItemProperties(this, entry.name, entry.directory, FileTypes.mime(entry.name, null));
        panel.add(R.string.property_source, selected.title());
        panel.addIfPresent(R.string.property_location, entry.relativePath());
        if (entry.directory) {
            var state = entry.skipped > 0 || result.limited() ? FolderSizes.State.PARTIAL : FolderSizes.State.EXACT;
            panel.folder(new FolderSizes.Result(entry.bytes, state, entry.files, entry.folders));
        } else panel.fileSize(entry.bytes);
        boolean canDelete = entry.parent != null && selected.delete() != null;
        if (!canDelete) panel.add(R.string.property_access, getText(R.string.property_read_only));
        var dialog = panel.dialog().setPositiveButton(R.string.close, null).create();
        for (int i = 0; i < actions.length; i++) {
            int action = actions[i];
            Button item = button(getText(action), () -> {
                dialog.dismiss();
                if (action == R.string.disk_map) { mode = 0; showFolder(entry); }
                else if (action == R.string.delete) confirmDelete(entry);
                else reveal(entry, action == R.string.container_open_file);
            });
            int icon;
            if (action == R.string.disk_map) icon = R.drawable.ic_ui_disk_analysis;
            else if (action == R.string.disk_open_in_manager) icon = R.drawable.ic_ui_folder;
            else if (action == R.string.delete) icon = R.drawable.ic_ui_delete;
            else icon = R.drawable.ic_ui_file;
            item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            item.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
            item.setCompoundDrawablePadding(dp(10));
            item.setCompoundDrawableTintList(item.getTextColors());
            if (action == R.string.delete) item.setEnabled(canDelete);
            panel.addControl(item);
        }
        dialog.show();
    }

    private void confirmDelete(DiskAnalysis.Node entry) {
        var target = selected;
        if (deletionProgress != null || target.delete() == null || entry.parent == null) return;
        CharSequence warning = entry.directory ? getString(R.string.delete_batch_confirm, 1) : getText(R.string.delete_confirm);
        new CaptureProtection.DialogBuilder(this).setTitle(entry.name).setMessage(warning).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, (dialog, which) -> delete(target, entry)).show();
    }

    private void delete(Target target, DiskAnalysis.Node entry) {
        TreePosition position = treePosition();
        choose.setEnabled(false);
        refresh.setEnabled(false);
        deletionProgress = new ConversionProgress(this, R.string.delete, entry.name, "", null);
        deletionProgress.update(new FileConverter.Progress(R.string.delete, 0, 0, 0));
        if (session != null) session.changed = true;
        worker.execute(() -> {
            boolean success;
            try {
                target.delete().delete(entry);
                success = true;
            } catch (IOException | RuntimeException unavailable) { success = false; }
            boolean removed = success;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                deletionProgress.dismiss();
                deletionProgress = null;
                choose.setEnabled(true);
                start(target, position);
                if (!removed) error();
            });
        });
    }

    private void reveal(DiskAnalysis.Node entry, boolean file) {
        if (selected.volume() != null) selected.reveal().accept(entry, file);
        else if (session != null) {
            var reveal = selected.reveal();
            session.action = () -> reveal.accept(entry, file);
            setResult(RESULT_OK);
            finish();
        }
    }

    private void returnResult(Uri folder, Uri file) {
        setResult(RESULT_OK, new Intent().setData(folder).putExtra(FILE, file));
        finish();
    }

    private void up() { if (current != null && current.parent != null) showFolder(current.parent); }
    @Override public void onBackPressed() {
        if (current != null && current.parent != null) up();
        else finish();
    }
    @Override protected void onResume() {
        super.onResume();
        if (permissionPending) {
            permissionPending = false;
            if (Environment.isExternalStorageManager()) chooseSource();
        }
    }
    @Override protected void onDestroy() {
        if (deletionProgress != null) deletionProgress.dismiss();
        cancel();
        worker.shutdownNow();
        super.onDestroy();
    }

    private void cancel() {
        if (insight != null) { insight.cancel(); insight = null; }
        if (scan != null) { scan.cancel(); scan = null; }
        if (ranking != null) { ranking.cancel(); ranking = null; }
    }
    private void error() { new CaptureProtection.DialogBuilder(this).setMessage(R.string.error).setPositiveButton(R.string.ok, null).show(); }
    private String size(long bytes) { return Formatter.formatFileSize(this, bytes); }
    private int dp(int n) { return UiControls.dp(this, n); }
    private LinearLayout column() { var view = new LinearLayout(this); view.setOrientation(LinearLayout.VERTICAL); return view; }
    private LinearLayout line() { var view = new LinearLayout(this); view.setGravity(Gravity.CENTER_VERTICAL); return view; }
    private LinearLayout.LayoutParams weighted() { return new LinearLayout.LayoutParams(0, -2, 1); }
    private LinearLayout card() { var card = column(); card.setPaddingRelative(dp(8), dp(6), dp(8), dp(6));
        card.setBackground(Appearance.card(this, palette, Appearance.effects(this))); return card; }
    private void addCard(LinearLayout parent, View card) {
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(dp(4), dp(4), dp(4), dp(6));
        parent.addView(card, params);
    }
    private TextView label(CharSequence value, int sp, int ink) {
        var view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(ink);
        view.setPaddingRelative(dp(6), dp(4), dp(6), dp(4));
        return view;
    }
    private Button button(CharSequence value, Runnable action) {
        return UiControls.text(this, value, palette.foreground(), palette.panel(), palette.accent(), action);
    }
    private Button icon(String glyph, int text, Runnable action) {
        return UiControls.icon(this, glyph, text, palette.foreground(), Color.TRANSPARENT, action);
    }
}
