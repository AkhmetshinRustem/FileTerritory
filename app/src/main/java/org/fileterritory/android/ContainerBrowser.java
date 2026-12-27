package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.text.format.Formatter;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.AbsListView;
import android.widget.GridView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

final class ContainerBrowser {
    interface DestinationPicker {
        void choose(String name, String mime, java.util.function.Consumer<android.net.Uri> selected);
    }
    interface UriPicker {
        void choose(java.util.function.Consumer<android.net.Uri> selected);
    }
    interface MultiPicker {
        void choose(java.util.function.Consumer<java.util.List<android.net.Uri>> selected);
    }
    interface NestedMount {
        void mount(ContainerBrowser parent, String name, java.util.concurrent.Callable<ContainerHeader.Source> source);
    }
    private static final int MAX_DEPTH = 128;
    private record Folder(FatRoot.Entry entry, String name) {
        long cluster() { return entry == null ? 0 : entry.cluster(); }
    }
    private enum Navigation { OPEN, UP, REFRESH }
    private static final class Volume {
        private record DocumentKey(FatRoot.Entry folder, FatRoot.Entry entry) {}
        final ContainerHeader.Session session;
        final String name;
        final String filesystem;
        final long bytes;
        final Volume parent;
        private final HashMap<DocumentKey, android.net.Uri> documents = new HashMap<>();
        private int references = 1;

        Volume(ContainerHeader.Result result, String name, Volume parent) {
            this.session = result.session();
            this.name = name;
            filesystem = result.filesystem();
            bytes = result.bytes();
            this.parent = parent;
        }
        synchronized boolean retain() {
            if (references == 0) return false;
            references++;
            return true;
        }
        synchronized android.net.Uri document(FatRoot.Entry folder, FatRoot.Entry entry) {
            if (references == 0) throw new IllegalStateException("Container closed");
            return documents.compute(new DocumentKey(folder, entry), (item, uri) -> {
                if (uri != null && ContainerDocumentProvider.available(uri)) return uri;
                if (uri != null) ContainerDocumentProvider.remove(uri);
                return ContainerDocumentProvider.register(session, item.folder(), item.entry());
            });
        }

        synchronized void edit(FatRoot.Entry folder, FatRoot.Entry entry, String name, boolean directory)
                throws java.io.IOException, java.security.GeneralSecurityException {
            if (references == 0 || (name == null && references != 1)) {
                throw new java.io.IOException("Container is in use by another tab or operation");
            }
            session.editDirectory(folder, entry, name, directory);
        }

        void release() {
            boolean last;
            synchronized (this) {
                last = --references == 0;
                if (last) {
                    documents.values().forEach(ContainerDocumentProvider::remove);
                    documents.clear();
                }
            }
            if (last) session.close();
        }
    }

    private final Activity activity;
    private final ExecutorService worker;
    private final ExecutorService sizeWorker;
    private final DestinationPicker destinationPicker;
    private final UriPicker batchDestination;
    private final MultiPicker importPicker;
    private final java.util.function.Predicate<android.net.Uri> safeOutput;
    private final java.util.function.Consumer<ContainerBrowser> openTab;
    private final java.util.function.Consumer<ContainerBrowser> unmount;
    private final NestedMount mount;
    private final Volume volume;
    private final ContainerHeader.Session session;
    private FatRoot.Listing root;
    private long rootRevision;
    private final String summary;
    private final ThumbnailLoader thumbnails;
    private final ThumbnailAdapter adapter = new ThumbnailAdapter();
    private final ArrayDeque<Folder> path = new ArrayDeque<>();
    private LinearLayout panel;
    private TextView title;
    private Button up;
    private volatile boolean closed;
    private AlertDialog properties;
    private FatRoot.Entry propertiesEntry;
    private ItemProperties.FolderDetails propertiesFolderDetails;
    private AbsListView list;
    private FrameLayout listingHost;
    private int mode, sort, typeFilter;
    private Button filterButton;
    private boolean tiles, descending;
    private final boolean showHiddenFiles, showHiddenFolders, showExtensions;
    private Appearance.Palette palette;
    private TextView status;
    private Button search;
    private final ArrayList<FatRoot.Entry> entries = new ArrayList<>();
    private final ArrayList<FatRoot.Entry> visible = new ArrayList<>();
    private final FolderScroll<Folder, String> scrollPositions = new FolderScroll<>();
    private final java.util.LinkedHashSet<FatRoot.Entry> selection = new java.util.LinkedHashSet<>();
    private LinearLayout folderToolbar, selectionBar;
    private TextView selectionCount;
    private Button exportSelected, selectVisible;
    private boolean selecting;
    private AtomicBoolean batchCancel;
    private final HashMap<FatRoot.Entry, FolderSizes.Result> folderSizes = new HashMap<>();
    private CancellationSignal sizeScan;
    private CancellationSignal searchTask;
    private String requestedFile;
    private boolean paused;
    private String directoryStatus = "";
    private boolean busy;
    private long listingRevision;
    private ContainerMediaDialog media;
    private android.app.Dialog photoDialog;
    private ImageGallery gallery;

    ContainerBrowser(Activity activity, ExecutorService worker, ExecutorService sizeWorker, ContainerHeader.Result volume,
            String name, String summary, DestinationPicker destinationPicker,
            UriPicker batchDestination, MultiPicker importPicker, java.util.function.Predicate<android.net.Uri> safeOutput,
            java.util.function.Consumer<ContainerBrowser> openTab,
            java.util.function.Consumer<ContainerBrowser> unmount, NestedMount mount, ContainerBrowser parent) {
        this(activity, worker, sizeWorker, new Volume(volume, name, parent == null ? null : parent.volume),
                volume.root(), new Folder(null, name), summary, destinationPicker, batchDestination, importPicker, safeOutput,
                openTab, unmount, mount);
    }

    private ContainerBrowser(Activity activity, ExecutorService worker, ExecutorService sizeWorker, Volume volume,
            FatRoot.Listing root, Folder start, String summary, DestinationPicker destinationPicker,
            UriPicker batchDestination, MultiPicker importPicker, java.util.function.Predicate<android.net.Uri> safeOutput,
            java.util.function.Consumer<ContainerBrowser> openTab,
            java.util.function.Consumer<ContainerBrowser> unmount, NestedMount mount) {
        this.activity = activity;
        this.worker = worker;
        this.sizeWorker = sizeWorker;
        this.destinationPicker = destinationPicker;
        this.batchDestination = batchDestination;
        this.importPicker = importPicker;
        this.safeOutput = safeOutput;
        this.openTab = openTab;
        this.unmount = unmount;
        this.mount = mount;
        this.volume = volume;
        session = volume.session;
        this.root = root;
        rootRevision = session.revision();
        this.summary = summary;
        thumbnails = new ThumbnailLoader(activity);
        var prefs = activity.getSharedPreferences("settings", 0);
        mode = prefs.getInt("display_mode", 0);
        boolean showHidden = prefs.getBoolean("hidden", true);
        showHiddenFiles = prefs.getBoolean("hidden_files", showHidden);
        showHiddenFolders = prefs.getBoolean("hidden_folders", showHidden);
        showExtensions = prefs.getBoolean("extensions", true);
        palette = Appearance.palette(activity);
        path.addLast(start);
    }

    String name() { return path.getFirst().name(); }
    String mountedName() { return volume.name; }

    boolean browsesContainerRoot() { return path.getLast().entry() == null; }

    StorageAnalysisActivity.Target analysisTarget(boolean entireContainer) {
        var folder = entireContainer ? new Folder(null, volume.name) : path.getLast();
        String title = folder.entry() == null ? folder.name() : volume.name + " · " + folder.name();
        return new StorageAnalysisActivity.Target(title, folder.entry(), cancel -> new DiskAnalysis.Source() {
            @Override public Object directoryIdentity(Object key) {
                return ContainerBrowser.directoryIdentity((FatRoot.Entry) key);
            }

            @Override public boolean read(Object key, java.util.function.Predicate<DiskAnalysis.Item> accept)
                    throws java.io.IOException {
                if (!volume.retain()) throw new java.io.IOException("Container closed");
                FatRoot.Listing listing;
                try { listing = session.list((FatRoot.Entry) key); }
                catch (java.security.GeneralSecurityException unavailable) { throw new java.io.IOException(unavailable); }
                finally { volume.release(); }
                for (var entry : listing.entries()) {
                    cancel.throwIfCanceled();
                    if (!accept.test(new DiskAnalysis.Item(entry, entry.name(), entry.directory(), entry.size()))) break;
                }
                return !listing.truncated();
            }
        }, null, (item, openFile) -> {
            var target = item.directory ? item : item.parent;
            var entry = (FatRoot.Entry) target.key;
            openNewTab(new Folder(entry, entry == null ? volume.name : entry.name()), openFile ? item.name : null);
        }, null, (item, check) -> {
            if (!volume.retain()) throw new java.io.IOException("Container closed");
            try {
                return session.sha256((FatRoot.Entry) item.key, () -> { check.run(); return false; });
            } catch (java.security.GeneralSecurityException failure) {
                throw new java.io.IOException(failure);
            } finally { volume.release(); }
        });
    }
    String mountedFilesystem() { return volume.filesystem; }
    boolean mountedWritable() { return session.writableText(); }
    long mountedBytes() { return volume.bytes; }

    boolean sharesMount(ContainerBrowser other) { return volume == other.volume; }

    boolean dependsOn(ContainerBrowser other) {
        for (Volume candidate = volume; candidate != null; candidate = candidate.parent) {
            if (candidate == other.volume) return true;
        }
        return false;
    }

    void attach(LinearLayout host) {
        boolean first = panel == null;
        Appearance.Palette selectedPalette = Appearance.palette(activity);
        if (!first && !selectedPalette.equals(palette)) {
            CharSequence details = status.getText();
            android.os.Parcelable scroll = list == null ? null : list.onSaveInstanceState();
            palette = selectedPalette;
            list = null;
            buildPanel();
            setLayout();
            updateSelectionBar();
            status.setText(details);
            search.setEnabled(!busy);
            list.setEnabled(!busy);
            up.setEnabled(!busy && path.size() > 1);
            if (scroll != null) list.onRestoreInstanceState(scroll);
        }
        if (first) buildPanel();
        host.addView(panel, new LinearLayout.LayoutParams(-1, 0, 1));
        paused = false;
        if (first && root == null) {
            setLayout();
            load(path.getLast(), Navigation.REFRESH);
        } else if (first) {
            showListing(root);
        } else {
            refreshThumbnails();
        }
        openRequestedFile();
    }

    void close() {
        if (closed) return;
        closed = true;
        if (batchCancel != null) batchCancel.set(true);
        if (searchTask != null) searchTask.cancel();
        stopSizeScan();
        closeMedia();
        if (properties != null) properties.dismiss();
        thumbnails.close();
        folderSizes.clear();
        volume.release();
    }

    private void buildPanel() {
        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        FrameLayout toolbarSlot = new FrameLayout(activity);
        folderToolbar = new LinearLayout(activity);
        folderToolbar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        up = control("←", R.string.back, this::navigateUp);
        folderToolbar.addView(up);
        title = new TextView(activity);
        title.setTextColor(palette.foreground());
        title.setTextSize(17);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setAccessibilityHeading(true);
        title.setText(path.getLast().name());
        folderToolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        folderToolbar.addView(control("⋮", R.string.folder_actions, this::catalogActions));
        toolbarSlot.addView(folderToolbar, new FrameLayout.LayoutParams(-1, -2));
        addSelectionBar(toolbarSlot);
        panel.addView(toolbarSlot);
        status = new TextView(activity);
        status.setTextColor(palette.muted());
        status.setVisibility(View.GONE);
        status.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                status.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
            }
            public void afterTextChanged(android.text.Editable s) {}
        });
        status.setPadding(dp(12), 0, dp(12), dp(4));
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        panel.addView(status);
        LinearLayout strip = new LinearLayout(activity);
        strip.setGravity(android.view.Gravity.CENTER_VERTICAL);
        strip.setBackgroundColor(palette.panel());
        search = UiControls.searchButton(activity, palette, this::chooseSearch);
        strip.addView(search, new LinearLayout.LayoutParams(0, dp(48), 1));
        strip.addView(control("⇅", R.string.sort, this::chooseSort));
        filterButton = control("≡", R.string.filter_label, this::chooseFilter);
        strip.addView(filterButton);
        strip.addView(control("▦", R.string.view_mode, this::chooseLayout));
        panel.addView(strip, new LinearLayout.LayoutParams(-1, -2));
        listingHost = new FrameLayout(activity);
        panel.addView(listingHost, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private Button control(String glyph, int label, Runnable action) {
        return UiControls.icon(activity, glyph, label, palette.foreground(), android.graphics.Color.TRANSPARENT, action);
    }

    private void addSelectionBar(FrameLayout toolbarSlot) {
        selectionBar = new LinearLayout(activity);
        selectionBar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        selectionBar.setBackgroundColor(palette.panel());
        selectionCount = new TextView(activity);
        selectionCount.setTextColor(palette.foreground());
        selectionCount.setPadding(dp(12), 0, 0, 0);
        selectionCount.setSingleLine(true);
        selectionCount.setEllipsize(android.text.TextUtils.TruncateAt.END);
        selectionCount.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        selectionBar.addView(selectionCount, new LinearLayout.LayoutParams(0, -2, 1));
        selectVisible = control("select_all", R.string.select_all, () -> {
            if (busy) return;
            if (allVisibleSelected()) selection.clear();
            else selection.addAll(visible);
            updateSelectionBar();
            adapter.notifyDataSetChanged();
        });
        selectionBar.addView(selectVisible);
        exportSelected = control("↓", R.string.container_export_selected, this::chooseBatchDestination);
        selectionBar.addView(exportSelected);
        selectionBar.addView(control("⋮", R.string.folder_actions, this::catalogActions));
        selectionBar.addView(control("×", R.string.cancel, () -> {
            if (batchCancel != null) batchCancel.set(true);
            else if (!busy) setSelecting(false);
        }));
        toolbarSlot.addView(selectionBar, new FrameLayout.LayoutParams(-1, -2));
        updateSelectionBar();
    }

    private void setSelecting(boolean selecting) {
        this.selecting = selecting;
        if (!selecting) selection.clear();
        updateSelectionBar();
        adapter.notifyDataSetChanged();
    }

    private void updateSelectionBar() {
        boolean exporting = batchCancel != null;
        folderToolbar.setVisibility(selecting || exporting ? View.INVISIBLE : View.VISIBLE);
        selectionBar.setVisibility(selecting || exporting ? View.VISIBLE : View.INVISIBLE);
        selectVisible.setVisibility(selecting ? View.VISIBLE : View.INVISIBLE);
        exportSelected.setVisibility(selecting ? View.VISIBLE : View.INVISIBLE);
        long total = 0;
        for (FatRoot.Entry entry : selection) {
            long size = exactSize(entry);
            if (size < 0 || size > Long.MAX_VALUE - total) {
                total = -1;
                break;
            }
            total += size;
        }
        String count = selecting ? activity.getString(R.string.container_selected_count, selection.size())
                : activity.getString(R.string.container_export);
        selectionCount.setText(selection.isEmpty() || total < 0 ? count
                : count + " · " + Formatter.formatFileSize(activity, total));
        UiControls.updateSelectAll(selectVisible, allVisibleSelected(), palette.foreground());
        selectVisible.setEnabled(!busy && (!visible.isEmpty() || !selection.isEmpty()));
        exportSelected.setEnabled(!busy && !selection.isEmpty());
    }

    private boolean allVisibleSelected() {
        return !selection.isEmpty() && selection.containsAll(visible);
    }

    private void chooseBatchDestination() {
        if (busy || selection.isEmpty()) return;
        chooseBatchDestination(java.util.List.copyOf(selection));
    }

    private void chooseBatchDestination(java.util.List<FatRoot.Entry> chosen) {
        if (busy) return;
        AlertDialog confirm = new CaptureProtection.DialogBuilder(activity).setTitle(R.string.container_export_selected)
                .setMessage(R.string.container_batch_confirm).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.container_export, (dialog, which) ->
                        batchDestination.choose(tree -> exportBatch(chosen, tree))).create();
        confirm.show();
    }

    private void exportBatch(java.util.List<FatRoot.Entry> chosen, android.net.Uri tree) {
        if (!attached() || busy) return;
        AtomicBoolean cancel = new AtomicBoolean();
        batchCancel = cancel;
        busy = true;
        up.setEnabled(false);
        search.setEnabled(false);
        list.setEnabled(false);
        updateSelectionBar();
        status.setText(R.string.container_batch_preparing);
        worker.execute(() -> {
            if (!volume.retain()) return;
            ContainerBatchExport.Result result;
            try {
                result = ContainerBatchExport.write(activity.getContentResolver(), tree,
                        activity.getString(R.string.container_batch_folder), session, chosen, safeOutput, cancel::get, (count, total) -> {
                            if (count % 10 != 0) return;
                            activity.runOnUiThread(() -> {
                                if (!closed) status.setText(activity.getString(R.string.container_batch_progress, count, total));
                            });
                        });
            } finally {
                volume.release();
            }
            activity.runOnUiThread(() -> {
                if (closed || activity.isDestroyed()) return;
                busy = false;
                batchCancel = null;
                list.setEnabled(true);
                search.setEnabled(true);
                up.setEnabled(path.size() > 1);
                updateSelectionBar();
                String report = result.sourceError() ? activity.getString(R.string.container_batch_source_error)
                        : result.destinationError() ? activity.getString(R.string.container_export_error)
                        : activity.getString(R.string.container_batch_done, result.saved(), result.failed());
                if (result.cancelled()) report += "\n" + activity.getString(R.string.container_batch_cancelled);
                if (result.partial()) report += "\n" + activity.getString(R.string.container_export_partial);
                status.setText(report);
            });
        });
    }

    private void showListing(FatRoot.Listing listing) {
        showListing(listing, false);
    }

    private void showListing(FatRoot.Listing listing, boolean refresh) {
        listingRevision = session.revision();
        if (refresh) selection.retainAll(listing.entries());
        else {
            selecting = false;
            selection.clear();
        }
        stopSizeScan();
        folderSizes.clear();
        thumbnails.clear();
        Folder current = path.getLast();
        String detail = listing.truncated() ? activity.getString(R.string.container_root_limit) : "";
        if (listing.entries().isEmpty()) detail = activity.getString(R.string.no_items);
        directoryStatus = detail;
        title.setText(current.name());
        up.setEnabled(path.size() > 1);
        entries.clear();
        entries.addAll(listing.entries());
        setLayout();
        list.setEnabled(true);
        applyFilter();
        if (rememberScroll()) scrollPositions.restore(current, list, index -> visible.get(index).name());
        else list.setSelection(0);
        startSizeScan();
    }

    private void startSizeScan() {
        if (paused || !attached() || sizeScan != null) return;
        var pending = entries.stream().filter(entry -> entry.directory()
                && !folderSizes.containsKey(entry) && (showHiddenFolders || !entry.name().startsWith("."))).toList();
        if (pending.isEmpty()) return;
        CancellationSignal cancel = new CancellationSignal();
        sizeScan = cancel;
        sizeWorker.execute(() -> {
            var items = new FolderSizes.Budget(50_000);
            var directories = new FolderSizes.Budget(512);
            var batch = new HashMap<FatRoot.Entry, FolderSizes.Result>();
            try {
                for (int i = 0; i < pending.size(); i++) {
                    cancel.throwIfCanceled();
                    FatRoot.Entry entry = pending.get(i);
                    batch.put(entry, ContainerFolderSizes.measure(entry, session::list, items, directories,
                            cancel::throwIfCanceled));
                    boolean finished = i == pending.size() - 1;
                    if (i == 0 || batch.size() >= 12 || finished) {
                        var sizes = new HashMap<>(batch);
                        batch.clear();
                        activity.runOnUiThread(() -> {
                            if (sizeScan != cancel || activity.isDestroyed() || !attached()) return;
                            folderSizes.putAll(sizes);
                            if (selecting) updateSelectionBar();
                            if (propertiesFolderDetails != null && sizes.containsKey(propertiesEntry)) {
                                propertiesFolderDetails.update(folderSizes.get(propertiesEntry));
                            }
                            if (finished) sizeScan = null;
                            if (finished && sort == 1) applyFilter();
                            else adapter.notifyDataSetChanged();
                        });
                    }
                }
            } catch (OperationCanceledException ignored) {}
        });
    }

    private void stopSizeScan() {
        if (sizeScan != null) {
            sizeScan.cancel();
            sizeScan = null;
        }
    }

    private void setLayout() {
        long photos = entries.stream().filter(entry -> mediaType(entry).startsWith("image/")).count();
        boolean desiredTiles = mode == 2 || (mode == 0 && photos >= 6 && photos * 2 >= entries.size());
        if (list != null && desiredTiles == tiles) return;
        tiles = desiredTiles;
        if (tiles) {
            GridView grid = new AdaptiveFileGrid(activity, 112);
            grid.setVerticalSpacing(dp(2));
            grid.setHorizontalSpacing(dp(2));
            list = grid;
        } else {
            ListView rows = new ListView(activity);
            rows.setItemsCanFocus(true);
            list = rows;
        }
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, index, id) -> {
            if (!busy && index < visible.size()) activate(visible.get(index));
        });
        listingHost.removeAllViews();
        listingHost.addView(list, new FrameLayout.LayoutParams(-1, -1));
    }

    private void activate(FatRoot.Entry entry) {
        if (busy) return;
        if (entry.directory()) {
            if (path.size() >= MAX_DEPTH || (entry.cluster() & 0x0000ffffffffffffL) < 2
                    || path.stream().anyMatch(folder -> folder.cluster() == entry.cluster())) {
                status.setText(R.string.container_directory_error);
                return;
            }
            load(new Folder(entry, entry.name()), Navigation.OPEN);
        } else openFile(entry);
    }

    private void catalogActions() {
        var actions = new java.util.LinkedHashMap<Integer, Runnable>();
        if (!busy) {
            actions.put(R.string.refresh, () -> load(path.getLast(), Navigation.REFRESH));
            actions.put(R.string.search_recursive, this::chooseSearch);
            actions.put(R.string.container_select_files, () -> setSelecting(true));
            if (canEditFolder()) {
                actions.put(R.string.create, () -> nameForEdit(null, true));
                actions.put(R.string.create_file, () -> nameForEdit(null, false));
                actions.put(R.string.zip_edit_add_files, () -> importPicker.choose(this::importFiles));
            }
            if (selecting && path.size() > 1) actions.put(R.string.back, this::navigateUp);
        }
        actions.put(R.string.properties, () -> showSecure(new CaptureProtection.DialogBuilder(activity)
                .setTitle(name()).setMessage(summary).setPositiveButton(R.string.ok, null)));
        actions.put(R.string.container_unmount, () -> unmount.accept(this));
        secure(UiControls.menu(new CaptureProtection.DialogBuilder(activity).setTitle(R.string.folder_actions), actions)
                .setNegativeButton(R.string.cancel, null));
    }

    private void chooseSearch() {
        SearchDialogs.prompt(activity, path.getLast().name(), this::searchSubfolders);
    }

    private boolean canEditFolder() {
        var folder = path.getLast().entry();
        return session.writable() && (folder == null || !folder.readOnly());
    }

    private void nameForEdit(FatRoot.Entry entry, boolean directory) {
        var input = new android.widget.EditText(activity);
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        int title = entry != null ? R.string.rename : directory ? R.string.create : R.string.create_file;
        input.setContentDescription(activity.getString(title));
        if (entry != null) {
            input.setText(entry.name());
            input.setSelectAllOnFocus(true);
        }
        secure(new CaptureProtection.DialogBuilder(activity).setTitle(title).setView(input).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, (dialog, choice) -> editFolder(entry, input.getText().toString(), directory)));
    }

    private void editFolder(FatRoot.Entry entry, String name, boolean directory) {
        Folder target = path.getLast();
        changeFolderContents(target, () -> volume.edit(target.entry(), entry, name, directory));
    }

    private void importFiles(java.util.List<android.net.Uri> files) {
        if (files.isEmpty() || !attached() || busy || !canEditFolder()) return;
        Folder target = path.getLast();
        var progress = new TransferProgress(activity, false, files.size());
        progress.showQueue(files.stream().map(uri -> android.net.Uri.decode(
                java.util.Objects.toString(uri.getLastPathSegment(), ""))).toList());
        changeFolderContents(target, () -> {
            var resolver = activity.getContentResolver();
            var result = TransferBatch.run(files, () -> closed || progress.cancelled(), (index, uri) -> {
                String name;
                try (var row = resolver.query(uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (row == null || !row.moveToFirst() || row.isNull(0)) throw new java.io.IOException("Missing file name");
                    name = row.getString(0);
                }
                progress.item(index, name);
                try (var input = resolver.openInputStream(uri)) {
                    if (input == null) throw new java.io.IOException("Missing source file");
                    byte[] bytes = input.readNBytes(ContainerHeader.Session.MAX_IMPORT_BYTES + 1);
                    try {
                        DocumentTree.checkCancelled(() -> closed || progress.cancelled());
                        session.importFile(target.entry(), name, bytes);
                        progress.bytes(bytes.length);
                    } finally { java.util.Arrays.fill(bytes, (byte) 0); }
                }
            });
            activity.runOnUiThread(() -> {
                progress.dismiss();
                if (!attached() || activity.isFinishing() || activity.isDestroyed()) return;
                String message = result.pending() == 0
                        ? activity.getString(R.string.copy_result, result.completed(), result.failed())
                        : activity.getString(R.string.copy_stopped_result, result.completed(), result.failed(), result.pending());
                secure(new CaptureProtection.DialogBuilder(activity).setMessage(message).setPositiveButton(R.string.ok, null));
            });
        });
    }

    private interface FolderChange { void run() throws Exception; }

    private void changeFolderContents(Folder target, FolderChange change) {
        if (!attached() || busy || !canEditFolder()) return;
        stopSizeScan();
        busy = true;
        list.setEnabled(false);
        status.setText(R.string.loading);
        worker.execute(() -> {
            boolean updated = false;
            try {
                change.run();
                updated = true;
            } catch (Exception unavailable) {
                // Keep the current listing if the requested edit cannot be completed.
            }
            boolean success = updated;
            activity.runOnUiThread(() -> {
                busy = false;
                if (!attached() || activity.isDestroyed()) return;
                list.setEnabled(true);
                if (success) load(target, Navigation.REFRESH);
                else status.setText(R.string.error);
            });
        });
    }

    private void searchSubfolders(String query, FolderSearch.Options options) {
        Folder current = path.getLast();
        var rootNode = new FolderSearch.Entry<>(directoryIdentity(current.entry()), current.name(), true, current.entry());
        CancellationSignal cancel = new CancellationSignal();
        searchTask = cancel;
        AlertDialog progress = new CaptureProtection.DialogBuilder(activity).setTitle(R.string.search_recursive).setMessage(R.string.loading)
                .setNegativeButton(R.string.cancel, null).create();
        progress.setOnDismissListener(dialog -> {
            cancel.cancel();
            if (searchTask == cancel) searchTask = null;
        });
        progress.show();
        worker.execute(() -> {
            if (!volume.retain()) return;
            FolderSearch.Result<FatRoot.Entry> found;
            try {
                var contents = new FileContentSearch(activity, query, cancel::throwIfCanceled);
                found = FolderSearch.find(rootNode, query, options, (folder, remaining) ->
                        searchChildren(folder, remaining, cancel), cancel::throwIfCanceled, ignored -> {},
                        entry -> contents.find(entry.name(), ContainerPreview.mime(entry.name()), entry.value().size(),
                                () -> openSearchInput(entry.value())));
                if (contents.limited()) found = new FolderSearch.Result<>(found.matches(), true, found.inaccessible());
            } catch (OperationCanceledException stopped) {
                return;
            } catch (RuntimeException unavailable) {
                found = new FolderSearch.Result<>(java.util.List.of(), false, 1);
            } finally {
                volume.release();
            }
            FolderSearch.Result<FatRoot.Entry> result = found;
            activity.runOnUiThread(() -> {
                if (cancel.isCanceled() || !attached() || activity.isDestroyed() || !progress.isShowing()) return;
                progress.dismiss();
                SearchDialogs.showResults(activity, result, this::openSearchResult);
            });
        });
    }

    private java.io.InputStream openSearchInput(FatRoot.Entry entry) throws java.io.IOException {
        try {
            byte[] bytes = session.readFile(entry, 24 * 1024 * 1024);
            return new java.io.ByteArrayInputStream(bytes) {
                @Override public void close() { java.util.Arrays.fill(bytes, (byte) 0); }
            };
        } catch (java.security.GeneralSecurityException unavailable) {
            throw new java.io.IOException(unavailable);
        }
    }

    private FolderSearch.Batch<FatRoot.Entry> searchChildren(FolderSearch.Entry<FatRoot.Entry> folder,
            int remaining, CancellationSignal cancel) throws java.io.IOException {
        FatRoot.Listing listing;
        try { listing = session.list(folder.value()); }
        catch (java.security.GeneralSecurityException failure) { throw new java.io.IOException(failure); }
        int scanned = 0;
        var found = new ArrayList<FolderSearch.Entry<FatRoot.Entry>>();
        for (FatRoot.Entry entry : listing.entries()) {
            cancel.throwIfCanceled();
            if (scanned == remaining) return new FolderSearch.Batch<>(found, scanned, true);
            scanned++;
            boolean isFolder = entry.directory();
            if (entry.name().startsWith(".") && !(isFolder ? showHiddenFolders : showHiddenFiles)) continue;
            String id = isFolder ? directoryIdentity(entry) : "file:" + folder.id() + "/" + scanned;
            found.add(new FolderSearch.Entry<>(id, entry.name(), isFolder, entry));
        }
        return new FolderSearch.Batch<>(found, scanned, listing.truncated());
    }

    private static String directoryIdentity(FatRoot.Entry entry) {
        return entry == null ? "root" : "dir:" + (entry.cluster() & 0x0000ffffffffffffL);
    }

    private void openSearchResult(FolderSearch.Match<FatRoot.Entry> match) {
        FatRoot.Entry entry = match.entry().value();
        if (entry.directory()) {
            openNewTab(new Folder(entry, entry.name()), null);
            return;
        }
        Folder parent = new Folder(match.parent().value(), match.parent().name());
        String[] actions = {activity.getString(R.string.container_open_file), activity.getString(R.string.search_open_parent)};
        secure(UiControls.menu(new CaptureProtection.DialogBuilder(activity).setTitle(entry.name()), actions, (dialog, which) -> {
            if (which == 0 && match.content() != null && match.content().page() >= 0) {
                openDocument(entry, PdfViewerActivity.class, match.content().page());
            } else openNewTab(parent, which == 0 ? entry.name() : null);
        }).setNegativeButton(R.string.cancel, null));
    }

    private void openNewTab(Folder start, String file) {
        if (!volume.retain()) return;
        var tab = new ContainerBrowser(activity, worker, sizeWorker, volume, null,
                start, summary, destinationPicker, batchDestination, importPicker, safeOutput, openTab, unmount, mount);
        tab.requestedFile = file;
        openTab.accept(tab);
    }

    private void openRequestedFile() {
        if (requestedFile == null || busy || !attached() || root == null) return;
        String file = requestedFile;
        requestedFile = null;
        for (FatRoot.Entry entry : entries) {
            if (!entry.directory() && entry.name().equals(file)) {
                openFile(entry);
                return;
            }
        }
        status.setText(R.string.error);
    }

    private void chooseSort() {
        if (busy) return;
        FileViewOptions.sort(activity, palette, true, new int[]{R.string.sort_name, R.string.sort_size, R.string.sort_type},
                sort, descending, value -> {
                    sort = value / 2;
                    descending = (value & 1) != 0;
                    applyFilter();
                });
    }

    private void chooseFilter() {
        if (busy) return;
        FileViewOptions.filter(activity, palette, true, typeFilter, value -> {
            typeFilter = value;
            applyFilter();
        });
    }

    private void chooseLayout() {
        if (busy) return;
        FileViewOptions.display(activity, palette, true, mode, value -> {
            mode = value;
            setLayout();
            applyFilter();
            list.requestLayout();
        });
    }

    private void secure(AlertDialog.Builder builder) {
        AlertDialog created = builder.create();
        created.show();
    }

    private static String mediaType(FatRoot.Entry entry) {
        return entry.directory() ? "" : java.util.Objects.toString(ContainerPreview.mime(entry.name()), "");
    }

    private void applyFilter() {
        if (busy || list == null) return;
        visible.clear();
        for (FatRoot.Entry entry : entries) {
            if (entry.name().startsWith(".") && !(entry.directory() ? showHiddenFolders : showHiddenFiles)) continue;
            if (FileViewOptions.matches(typeFilter, entry.directory(), typeFilter >= 2 ? mediaType(entry) : null)) visible.add(entry);
        }
        FileViewOptions.filterState(filterButton, typeFilter, palette);
        visible.sort(catalogOrdering());
        updateSelectionBar();
        adapter.notifyDataSetChanged();
        if ((!entries.isEmpty() || typeFilter != 0) && visible.isEmpty()) status.setText(R.string.no_matches);
        else status.setText(directoryStatus);
    }

    private java.util.Comparator<FatRoot.Entry> catalogOrdering() {
        java.util.Comparator<FatRoot.Entry> byName =
                java.util.Comparator.comparing(FatRoot.Entry::name, String.CASE_INSENSITIVE_ORDER);
        java.util.Comparator<FatRoot.Entry> by = switch (sort) {
            case 1 -> java.util.Comparator.comparingLong(this::exactSize);
            case 2 -> java.util.Comparator.comparing(ContainerBrowser::mediaType);
            default -> byName;
        };
        if (descending) by = by.reversed();
        return java.util.Comparator.comparing((FatRoot.Entry entry) -> !entry.directory())
                .thenComparing(entry -> sort == 1 && exactSize(entry) < 0)
                .thenComparing(by).thenComparing(byName);
    }

    private long exactSize(FatRoot.Entry entry) {
        if (!entry.directory()) return entry.size();
        FolderSizes.Result size = folderSizes.get(entry);
        return size != null && size.state() == FolderSizes.State.EXACT ? size.bytes() : -1;
    }

    private void fileActions(FatRoot.Entry entry) {
        var actions = new java.util.LinkedHashMap<Integer, Runnable>();
        if (entry.directory()) {
            actions.put(R.string.new_tab, () -> openNewTab(new Folder(entry, entry.name()), null));
        } else {
            actions.put(R.string.container_open_file, () -> openFile(entry));
            if (documentViewer(entry) != null) {
                actions.put(R.string.open_external, () -> sendDocument(entry, false));
                actions.put(R.string.share_item, () -> sendDocument(entry, true));
            }
            actions.put(R.string.container_action, () -> mount.mount(this, entry.name(), () -> openNested(entry)));
            actions.put(R.string.checksum, () -> checksum(entry));
        }
        actions.put(R.string.properties, () -> showProperties(entry));
        if (canEditFolder() && !entry.directory() && entry.size() <= ContainerHeader.Session.MAX_IMPORT_BYTES) {
            Folder target = path.getLast();
            actions.put(R.string.duplicate_item, () -> changeFolderContents(target,
                    () -> session.duplicateFile(target.entry(), entry)));
        }
        if (canEditFolder() && !entry.readOnly()) {
            actions.put(R.string.rename, () -> nameForEdit(entry, entry.directory()));
            actions.put(R.string.delete, () -> secure(new CaptureProtection.DialogBuilder(activity)
                    .setTitle(entry.name()).setMessage(R.string.delete_confirm).setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete, (dialog, choice) -> editFolder(entry, null, entry.directory()))));
        }
        actions.put(R.string.container_export, entry.directory()
                ? () -> chooseBatchDestination(java.util.List.of(entry)) : () -> confirmExport(entry));
        actions.put(selection.contains(entry) ? R.string.unselect_action : R.string.select_action,
                () -> toggleSelection(entry));
        secure(UiControls.menu(new CaptureProtection.DialogBuilder(activity).setTitle(entry.name()), actions)
                .setNegativeButton(R.string.cancel, null));
    }

    private void toggleSelection(FatRoot.Entry entry) {
        if (busy) return;
        if (!selection.remove(entry)) selection.add(entry);
        setSelecting(true);
    }

    private ContainerHeader.Source openNested(FatRoot.Entry entry) throws java.io.IOException, java.security.GeneralSecurityException {
        if (!volume.retain()) throw new java.io.IOException("Parent volume closed");
        try {
            return session.openNestedSource(entry, volume::release);
        } catch (java.io.IOException | java.security.GeneralSecurityException | RuntimeException failure) {
            volume.release();
            throw failure;
        }
    }

    private void showProperties(FatRoot.Entry entry) {
        propertiesEntry = entry;
        var details = new ItemProperties(activity, entry.name(), entry.directory(), FileTypes.mime(entry.name(), null));
        String folder = path.stream().skip(1).map(Folder::name).collect(java.util.stream.Collectors.joining("/"));
        details.add(R.string.property_location, "/" + folder);
        details.add(R.string.property_source, name());
        boolean writable = canEditFolder() && !entry.readOnly()
                || session.canReplace(entry) && (path.getLast().entry() == null || !path.getLast().entry().readOnly());
        details.add(R.string.property_access, activity.getString(writable
                ? R.string.property_write : R.string.property_read_only));
        if (entry.directory()) propertiesFolderDetails = details.folder(folderSizes.get(entry));
        else details.add(R.string.sort_size, ItemProperties.size(activity, entry.size()));
        properties = showSecure(details.dialog());
        properties.setOnDismissListener(d -> {
            properties = null;
            propertiesEntry = null;
            propertiesFolderDetails = null;
        });
    }

    private void checksum(FatRoot.Entry entry) {
        var cancelled = new AtomicBoolean();
        AlertDialog progress = new CaptureProtection.DialogBuilder(activity).setTitle(R.string.checksum)
                .setMessage(R.string.loading).setNegativeButton(R.string.cancel, null).create();
        progress.show();
        progress.setOnDismissListener(d -> cancelled.set(true));
        worker.execute(() -> {
            String digest = null;
            try {
                digest = session.sha256(entry, () -> closed || cancelled.get());
            } catch (java.io.IOException | java.security.GeneralSecurityException ignored) {
                // The storage may have disconnected or the operation was cancelled.
            }
            String result = digest;
            activity.runOnUiThread(() -> {
                if (!progress.isShowing() || activity.isDestroyed()) return;
                progress.dismiss();
                if (attached()) {
                    showSecure(new CaptureProtection.DialogBuilder(activity).setTitle(R.string.checksum)
                            .setMessage(result == null ? activity.getString(R.string.error) : entry.name() + "\n" + result));
                }
            });
        });
    }

    private void confirmExport(FatRoot.Entry entry) {
        AlertDialog confirm = new CaptureProtection.DialogBuilder(activity).setTitle(R.string.container_export)
                .setMessage(R.string.container_export_confirm).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.container_export, (dialog, which) -> {
                    String mime = java.util.Objects.toString(ContainerPreview.mime(entry.name()), "application/octet-stream");
                    destinationPicker.choose(entry.name(), mime, uri -> export(entry, uri));
                }).create();
        confirm.show();
    }

    private void export(FatRoot.Entry entry, android.net.Uri destination) {
        if (!attached() || busy) return;
        busy = true;
        list.setEnabled(false);
        search.setEnabled(false);
        up.setEnabled(false);
        status.setText(R.string.loading);
        worker.execute(() -> {
            int result = R.string.container_export_done;
            try (java.io.OutputStream output = activity.getContentResolver().openOutputStream(destination, "w")) {
                if (output == null) throw new java.io.IOException("Cannot open output");
                session.copyTo(entry, output, () -> closed);
            } catch (Exception failure) {
                result = R.string.container_export_error;
                try {
                    if (!android.provider.DocumentsContract.deleteDocument(activity.getContentResolver(), destination)) {
                        result = R.string.container_export_partial;
                    }
                } catch (Exception ignored) {
                    result = R.string.container_export_partial;
                }
            }
            int message = result;
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed() || closed) return;
                busy = false;
                list.setEnabled(true);
                search.setEnabled(true);
                up.setEnabled(path.size() > 1);
                status.setText(message);
                startSizeScan();
            });
        });
    }

    private void openFile(FatRoot.Entry entry) {
        if (busy) return;
        String type = ContainerPreview.mime(entry.name());
        if (type != null && type.startsWith("image/")) {
            showGallery(entry);
            return;
        }
        if (type != null && (type.startsWith("audio/") || type.startsWith("video/"))) {
            closeMedia();
            ContainerMediaDialog playback = new ContainerMediaDialog(activity, session, entry, type.startsWith("video/"), worker);
            media = playback;
            playback.show(() -> { if (media == playback) media = null; });
            return;
        }
        Class<?> viewer = documentViewer(entry);
        if (viewer != null) {
            openDocument(entry, viewer, 0);
            return;
        }
        showSecure(new CaptureProtection.DialogBuilder(activity).setTitle(entry.name()).setMessage(
                describe(entry) + "\n" + activity.getString(R.string.container_preview_unsupported)));
    }

    private void openDocument(FatRoot.Entry entry, Class<?> viewer, int page) {
        activity.startActivity(new android.content.Intent(activity, viewer)
                .setData(volume.document(path.getLast().entry(), entry)).putExtra("name", entry.name()).putExtra("page", page));
    }

    private static Class<?> documentViewer(FatRoot.Entry entry) {
        if ("application/pdf".equals(ContainerPreview.mime(entry.name()))) return PdfViewerActivity.class;
        return ContainerPreview.kind(entry.name()) == ContainerPreview.Kind.TEXT
                || CodeSyntax.forFile(entry.name()) != CodeSyntax.Mode.NONE ? TextEditorActivity.class : null;
    }

    private void sendDocument(FatRoot.Entry entry, boolean share) {
        var uri = volume.document(path.getLast().entry(), entry);
        String mime = java.util.Objects.toString(ContainerPreview.mime(entry.name()), "text/plain");
        var intent = share ? new android.content.Intent(android.content.Intent.ACTION_SEND).setType(mime)
                .putExtra(android.content.Intent.EXTRA_STREAM, uri) : FileAssociations.view(uri, mime);
        intent.setClipData(android.content.ClipData.newRawUri(entry.name(), uri));
        intent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { activity.startActivity(android.content.Intent.createChooser(intent, entry.name())); }
        catch (RuntimeException unavailable) { status.setText(R.string.error); }
    }

    private void showGallery(FatRoot.Entry selected) {
        closeMedia();
        var photos = new ArrayList<ImageGallery.Photo>();
        int selectedIndex = -1;
        var images = entries.stream().filter(entry -> mediaType(entry).startsWith("image/")
                && (showHiddenFiles || !entry.name().startsWith("."))).sorted(catalogOrdering()).toList();
        for (FatRoot.Entry entry : images) {
            if (entry.equals(selected)) selectedIndex = photos.size();
            photos.add(new ImageGallery.Photo(entry.name(), entry.size(), -1, () -> loadPhoto(entry)));
        }
        if (selectedIndex < 0) {
            selectedIndex = photos.size();
            photos.add(new ImageGallery.Photo(selected.name(), selected.size(), -1, () -> loadPhoto(selected)));
        }
        photoDialog = MediaStage.privateDialog(activity);
        var opened = new ImageGallery(activity, photoDialog.getWindow(), photos, selectedIndex, photoDialog::dismiss);
        gallery = opened;
        photoDialog.setContentView(opened.stage);
        photoDialog.setOnDismissListener(dialog -> {
            opened.close();
            if (gallery == opened) {
                gallery = null;
                photoDialog = null;
            }
        });
        photoDialog.show();
        photoDialog.getWindow().setLayout(-1, -1);
        opened.fullscreen();
    }

    private ImageGallery.Decoded loadPhoto(FatRoot.Entry entry)
            throws java.io.IOException, java.security.GeneralSecurityException {
        int[] dimensions = new int[2];
        String[] mime = new String[1];
        android.graphics.Bitmap bitmap;
        if (entry.size() > ContainerPreview.Kind.IMAGE.limit) {
            bitmap = ThumbnailLoader.decodeLargeImage(session, entry, 2560, dimensions);
            if (bitmap == null) throw new java.io.IOException("Unsupported image");
        } else {
            byte[] bytes = session.readFile(entry, ContainerPreview.Kind.IMAGE.limit);
            try {
                bitmap = android.graphics.ImageDecoder.decodeBitmap(
                        android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)), (decoder, info, source) -> {
                            dimensions[0] = info.getSize().getWidth();
                            dimensions[1] = info.getSize().getHeight();
                            mime[0] = info.getMimeType();
                            int edge = Math.max(dimensions[0], dimensions[1]);
                            if (edge > 2560) decoder.setTargetSampleSize(1 + (edge - 1) / 2560);
                            decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                        });
            } finally {
                java.util.Arrays.fill(bytes, (byte) 0);
            }
        }
        var drawable = new android.graphics.drawable.BitmapDrawable(activity.getResources(), bitmap);
        return new ImageGallery.Decoded(drawable, dimensions[0], dimensions[1], mime[0]);
    }

    private AlertDialog showSecure(AlertDialog.Builder builder) {
        AlertDialog preview = builder.setPositiveButton(R.string.close, null).create();
        preview.show();
        return preview;
    }

    boolean goUp() {
        if (busy) return true;
        if (path.size() == 1) return false;
        navigateUp();
        return true;
    }

    private boolean attached() {
        return !closed && panel != null && panel.getParent() != null;
    }

    void detach() {
        pauseMedia();
        if (panel != null && panel.getParent() instanceof ViewGroup host) host.removeView(panel);
    }

    void pauseMedia() {
        paused = true;
        stopSizeScan();
        thumbnails.clear();
        if (media != null) media.pause();
        if (gallery != null) gallery.pause();
    }

    void refreshThumbnails() {
        paused = false;
        if (attached()) {
            if (!busy && listingRevision != session.revision()) {
                load(path.getLast(), Navigation.REFRESH);
                return;
            }
            adapter.notifyDataSetChanged();
            if (!busy) startSizeScan();
        }
        if (gallery != null) gallery.resume();
    }

    void configurationChanged(android.content.res.Configuration configuration) {
        if (media != null) media.configurationChanged(configuration);
        if (gallery != null) gallery.stage.requestApplyInsets();
    }

    void closeMedia() {
        if (photoDialog != null) photoDialog.dismiss();
        if (media != null) {
            ContainerMediaDialog playback = media;
            media = null;
            playback.dismiss();
        }
    }

    private int dp(int value) {
        return Math.round(activity.getResources().getDisplayMetrics().density * value);
    }

    private final class ThumbnailAdapter extends BaseAdapter {
        @Override public int getCount() { return visible.size(); }
        @Override public FatRoot.Entry getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View reusable, ViewGroup parent) {
            ThumbnailRow row = reusable instanceof ThumbnailRow old && old.tile == tiles ? old : new ThumbnailRow(tiles);
            FatRoot.Entry entry = getItem(position);
            String mime = mediaType(entry);
            boolean media = mime.startsWith("image/") || mime.startsWith("video/");
            row.symbol.setText(entry.directory() ? "▣" : mime.startsWith("video/") ? "▶" : "▫");
            row.image.setVisibility(media ? View.VISIBLE : View.GONE);
            String size = describe(entry);
            int dot = entry.name().lastIndexOf('.');
            String name = !showExtensions && !entry.directory() && dot > 0
                    ? entry.name().substring(0, dot) : entry.name();
            row.label.setText(name);
            row.detail.setText(size);
            row.launch.setContentDescription(name + ", " + size);
            row.launch.setOnClickListener(view -> {
                if (tiles && selecting) toggleSelection(entry);
                else activate(entry);
            });
            UiControls.longAction(row.launch, activity.getString(R.string.item_actions, entry.name()),
                    () -> { if (!busy) fileActions(entry); });
            if (tiles) {
                boolean selected = selection.contains(entry);
                row.launch.setSelected(selected);
                ((GalleryCell) row.frame).showBadge(selected, mime.startsWith("video/"));
            } else {
                row.check.setOnCheckedChangeListener(null);
                row.check.setVisibility(selecting ? View.VISIBLE : View.INVISIBLE);
                row.check.setChecked(selection.contains(entry));
                row.check.setEnabled(!busy);
                row.check.setContentDescription(activity.getString(R.string.select_item, entry.name()));
                row.check.setOnCheckedChangeListener((view, checked) -> {
                    if (checked) selection.add(entry);
                    else selection.remove(entry);
                    updateSelectionBar();
                });
                row.more.setContentDescription(activity.getString(R.string.item_actions, entry.name()));
                row.more.setOnClickListener(view -> { if (!busy) fileActions(entry); });
            }
            thumbnails.bindContainer(row.image, session, entry, media ? mime : null);
            return row;
        }
    }

    private final class ThumbnailRow extends LinearLayout {
        final boolean tile;
        final LinearLayout launch;
        final ImageView image;
        final TextView label, detail, symbol;
        final Button more;
        final android.widget.CheckBox check;
        final FrameLayout frame;

        ThumbnailRow(boolean tile) {
            super(activity);
            this.tile = tile;
            setOrientation(tile ? VERTICAL : HORIZONTAL);
            setGravity(android.view.Gravity.CENTER_VERTICAL);
            if (!tile) setPadding(dp(4), 0, dp(4), 0);
            if (tile) setBackgroundColor(palette.tile());
            launch = new LinearLayout(activity);
            launch.setOrientation(tile ? VERTICAL : HORIZONTAL);
            launch.setGravity(android.view.Gravity.CENTER_VERTICAL);
            launch.setFocusable(true);
            frame = tile ? new GalleryCell(activity) : new FrameLayout(activity);
            image = new ImageView(activity);
            image.setScaleType(tile ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            symbol = new TextView(activity);
            symbol.setGravity(android.view.Gravity.CENTER);
            symbol.setTextSize(24);
            symbol.setTextColor(palette.accent());
            symbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            frame.addView(symbol, new FrameLayout.LayoutParams(-1, -1));
            frame.addView(image, new FrameLayout.LayoutParams(-1, -1));
            launch.addView(frame, new LayoutParams(tile ? -1 : dp(48), tile ? -2 : dp(48)));
            label = new TextView(activity);
            label.setPadding(dp(8), 0, dp(4), 0);
            label.setTextSize(14);
            if (tile) label.setTextColor(palette.foreground());
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout metadata = new LinearLayout(activity);
            metadata.setOrientation(VERTICAL);
            metadata.addView(label);
            detail = new TextView(activity);
            detail.setPadding(dp(8), 0, dp(4), dp(2));
            detail.setTextSize(12);
            if (tile) detail.setTextColor(palette.muted());
            detail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            metadata.addView(detail);
            if (tile) {
                var settings = activity.getSharedPreferences("settings", 0);
                float scale = settings.getInt("font_percent", 100) / 100f;
                if (settings.getBoolean("font_bold", false)) {
                    label.setTypeface(null, android.graphics.Typeface.BOLD);
                    detail.setTypeface(null, android.graphics.Typeface.BOLD);
                }
                GalleryCell.compactLabel(label, 11, scale);
                GalleryCell.compactLabel(detail, 10, scale);
                metadata.setPadding(0, dp(2), 0, dp(3));
            }
            launch.addView(metadata, tile ? new LayoutParams(-1, -2) : new LayoutParams(0, -2, 1));
            addView(launch, tile ? new LayoutParams(-1, -2) : new LayoutParams(0, -2, 1));
            if (tile) {
                check = null;
                more = null;
                return;
            }
            check = new android.widget.CheckBox(activity);
            check.setButtonTintList(android.content.res.ColorStateList.valueOf(palette.accent()));
            check.setMinimumHeight(dp(48));
            check.setMinimumWidth(dp(48));
            more = control("⋮", R.string.properties, () -> {});
            LinearLayout controls = new LinearLayout(activity);
            controls.addView(check, new LayoutParams(dp(48), -2));
            controls.addView(more, new LayoutParams(dp(48), -2));
            addView(controls, new LayoutParams(-2, -2));
        }
    }

    private String describe(FatRoot.Entry entry) {
        String size = sizeLabel(entry);
        return entry.directory() ? activity.getString(R.string.folder) + " · " + size : size;
    }

    private String sizeLabel(FatRoot.Entry entry) {
        if (entry.directory()) return FolderSizes.label(activity, folderSizes.get(entry));
        return entry.size() < 0 ? activity.getString(R.string.unknown) : Formatter.formatFileSize(activity, entry.size());
    }

    private void navigateUp() {
        if (busy || path.size() <= 1) return;
        if (path.size() == 2 && rootRevision == session.revision()) {
            saveScroll();
            path.removeLast();
            showListing(root);
            return;
        }
        java.util.Iterator<Folder> folders = path.descendingIterator();
        folders.next();
        load(folders.next(), Navigation.UP);
    }

    private void load(Folder target, Navigation direction) {
        if (busy) return;
        saveScroll();
        stopSizeScan();
        busy = true;
        list.setEnabled(false);
        search.setEnabled(false);
        up.setEnabled(false);
        status.setText(R.string.loading);
        worker.execute(() -> {
            FatRoot.Listing result = null;
            try {
                result = session.list(target.entry());
            } catch (java.io.IOException | java.security.GeneralSecurityException ignored) {
                // The container may be malformed or the storage may have disconnected.
            }
            FatRoot.Listing loaded = result;
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed() || closed) return;
                busy = false;
                search.setEnabled(true);
                if (loaded == null) {
                    list.setEnabled(true);
                    up.setEnabled(path.size() > 1);
                    status.setText(R.string.container_directory_error);
                    startSizeScan();
                    return;
                }
                if (direction == Navigation.OPEN) path.addLast(target);
                else if (direction == Navigation.UP) path.removeLast();
                if (path.size() == 1) {
                    root = loaded;
                    rootRevision = session.revision();
                }
                showListing(loaded, direction == Navigation.REFRESH);
                openRequestedFile();
            });
        });
    }

    private boolean rememberScroll() {
        return activity.getSharedPreferences("settings", 0).getBoolean("remember_scroll", true);
    }

    private void saveScroll() {
        if (rememberScroll()) scrollPositions.save(path.getLast(), list, index -> visible.get(index).name());
    }
}










