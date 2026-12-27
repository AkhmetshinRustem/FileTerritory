package org.fileterritory.android;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    private static final int PICK = 11;
    private static final int PICK_KEYFILES = 12;
    private static final int PICK_EXPORT = 13;
    private static final int PICK_BATCH_EXPORT = 14;
    private static final int DISK_ANALYSIS = 15;
    private static final int OPEN_ARCHIVE_TAB = 16;
    private static final int PICK_CONTAINER_FILE = 17;
    private String analysisSession;
    private java.util.function.Consumer<Uri> exportResult;
    private java.util.function.Consumer<Uri> batchExportResult;
    private java.util.function.Consumer<List<Uri>> containerImportResult;
    private java.util.function.Consumer<List<Uri>> keyfilesResult;
    private android.content.SharedPreferences prefs;
    private LinearLayout root, body, tabBar, folderToolbar, selectionToolbar, clipboardControls, navigation;
    private HorizontalScrollView tabStrip;
    private final ArrayList<Tab> tabs = new ArrayList<>();
    private int active = -1, section = 0, generation = 0;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService mounts = Executors.newSingleThreadExecutor();
    private final ExecutorService sizeWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService searches = Executors.newSingleThreadExecutor();
    private CancellationSignal searchTask;
    private ScrollView settingsScroll;
    private int settingsPosition;
    private CancellationSignal sizeScan;
    private int bg, fg, muted, accent;
    private Appearance.Palette palette;
    private float fontScale;
    private boolean boldText;
    private LinkedHashMap<Uri, Entry> selection = new LinkedHashMap<>();
    private final ArrayList<Entry> clipboard = new ArrayList<>();
    private Tab selectionTab;
    private Uri moveSource;
    private final ArrayList<Entry> visibleEntries = new ArrayList<>();
    private List<Entry> currentEntries = Collections.emptyList();
    private TextView selectionSummary, clipboardSummary;
    private Button selectAllButton, copySelectionButton, pasteSelectionButton, deleteSelectionButton,
            renameSelectionButton, archiveSelectionButton, shareSelectionButton, moreSelectionButton;
    private Button pasteButton, clearClipboardButton;
    private boolean selectingFiles;
    private Uri propertyFolderUri;
    private ItemProperties.FolderDetails propertyFolderDetails;
    private boolean copying, writingZip;
    private TransferProgress transferProgress;
    private record StorageRequest(String id, String name) {}
    private StorageRequest requestedStorage;
    private boolean requestedFolderPicker;
    private android.os.storage.StorageManager storageManager;
    private final android.os.storage.StorageManager.StorageVolumeCallback storageCallback =
            new android.os.storage.StorageManager.StorageVolumeCallback() {
                @Override public void onStateChanged(android.os.storage.StorageVolume volume) {
                    if (!isDestroyed() && section == 0 && active < 0) render();
                }
            };
    private ContainerBrowser displayedContainer;
    private ThumbnailLoader thumbnails;
    private FileAssociations associations;
    private FileGridAdapter<Entry> gridAdapter;
    private AbsListView displayedFiles;
    private Tab displayedTab;
    private Uri displayedFolder;
    private SshTerminal networkTerminal;
    private com.jcraft.jsch.Session terminalSession;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable refreshGrid = () -> { if (gridAdapter != null) gridAdapter.notifyDataSetChanged(); };
    static class Tab {
        final String id = UUID.randomUUID().toString();
        ArchiveTabState archive;
        final LinkedHashMap<Uri, Entry> selection = new LinkedHashMap<>();
        Uri selectionFolder;
        boolean selecting;
        int filter;
        String sort;
        boolean descending;
        final FolderScroll<Uri, Uri> scrollPositions = new FolderScroll<>();
        Uri searchFolder;
        final Uri root;
        final ContainerBrowser container;
        final ArrayList<Uri> path = new ArrayList<>();
        final ArrayList<String> names = new ArrayList<>();

        Tab(Uri root, String name) {
            this.root = root;
            container = null;
            path.add(root);
            names.add(name);
        }

        Tab(ContainerBrowser container) {
            root = null;
            this.container = container;
        }

        Uri current() { return path.get(path.size() - 1); }
        String name() { return container == null ? names.get(names.size() - 1) : container.name(); }
    }
    static class Entry { Uri uri; String name, mime; long size, date; int flags; boolean dir; FolderSizes.Result folderSize; }
    private record RetainedTabs(List<Tab> tabs, int active, int section, int settingsPosition) {}

    @Override public Object onRetainNonConfigurationInstance() {
        rememberScroll();
        if (settingsScroll != null) settingsPosition = settingsScroll.getScrollY();
        Tab selected = active >= 0 ? tabs.get(active) : null;
        List<Tab> retained = tabs.stream().filter(tab -> tab.container == null).toList();
        return new RetainedTabs(retained, selected == null ? -1 : retained.indexOf(selected), section, settingsPosition);
    }

    @Override public void onCreate(Bundle b) { super.onCreate(b); prefs=getSharedPreferences("settings",0); thumbnails=new ThumbnailLoader(this); associations=new FileAssociations(this);
        if (getLastNonConfigurationInstance() instanceof RetainedTabs retained) {
            tabs.addAll(retained.tabs());
            for (Tab tab : tabs) {
                if ((getPackageName() + ".local").equals(tab.root.getAuthority())
                        && "primary".equals(DocumentsContract.getDocumentId(tab.root))) {
                    tab.names.set(0, getString(R.string.internal_storage));
                }
            }
            active = retained.active();
            section = retained.section();
            settingsPosition = retained.settingsPosition();
        }
        applyLanguage(); draw(); storageManager=getSystemService(android.os.storage.StorageManager.class);
        storageManager.registerStorageVolumeCallback(getMainExecutor(),storageCallback); }
    private void applyLanguage() {
        if (!prefs.contains("language")) return;
        var manager = getSystemService(android.app.LocaleManager.class);
        String legacy = prefs.getString("language", "");
        prefs.edit().remove("language").apply();
        if (!legacy.isEmpty() && manager.getApplicationLocales().isEmpty()) {
            manager.setApplicationLocales(android.os.LocaleList.forLanguageTags(legacy));
        }
    }
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+0.5f);}
    private TextView text(String s,int size,int color){TextView v=new TextView(this);v.setText(s);v.setTextSize(size * fontScale);if(boldText)v.setTypeface(null,android.graphics.Typeface.BOLD);v.setTextColor(color);v.setPadding(dp(16),dp(10),dp(16),dp(10));return v;}
    private android.graphics.drawable.GradientDrawable surface(int color,int radius){android.graphics.drawable.GradientDrawable d=new android.graphics.drawable.GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    private Button button(String label, Runnable action) {
        Button button = UiControls.text(this, label, fg, palette.tile(), accent, action);
        button.setTextSize(14 * fontScale);
        if (boldText) button.setTypeface(null, android.graphics.Typeface.BOLD);
        return button;
    }
    private Button control(String glyph, int label, Runnable action) {
        return UiControls.icon(this, glyph, label, fg, Color.TRANSPARENT, action);
    }
    private void draw(){
        rememberScroll();
        palette=Appearance.palette(this);boolean light=palette.light();bg=palette.background();fg=palette.foreground();muted=palette.muted();accent=palette.accent();fontScale=prefs.getInt("font_percent",100)/100f;boldText=prefs.getBoolean("font_bold",false);
        getWindow().setDecorFitsSystemWindows(false);
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);Appearance.backdrop(root,palette,Appearance.effects(this));setContentView(root);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            int ime = WindowInsets.Type.ime();
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | ime);
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            if (navigation != null) navigation.setVisibility(insets.isVisible(ime) ? View.GONE : View.VISIBLE);
            return insets;
        });
        getWindow().setStatusBarColor(bg);getWindow().setNavigationBarColor(bg);
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        WindowInsetsController insetsController = getWindow().getInsetsController();
        if (insetsController != null) insetsController.setSystemBarsAppearance(light ? bars : 0, bars);
        tabStrip = new HorizontalScrollView(this);
        tabStrip.setHorizontalScrollBarEnabled(false);
        tabStrip.setBackgroundColor(Appearance.blend(bg, palette.panel(), 56));
        tabBar = new LinearLayout(this);
        tabBar.setPaddingRelative(dp(8), dp(4), dp(8), dp(4));
        tabStrip.addView(tabBar);
        root.addView(tabStrip);
        drawTabs();
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        addBottomNavigation(); root.requestApplyInsets(); render();
    }
    private void addBottomNavigation() {
        LinearLayout nav = UiControls.column(this, 660);
        FrameLayout surround = new FrameLayout(this);
        surround.setBackgroundColor(palette.panel());
        navigation = nav;
        nav.setPadding(dp(8), dp(4), dp(8), dp(4));
        nav.setBaselineAligned(false);
        nav.setBackgroundColor(palette.panel());
        int[] labels = {R.string.storage, R.string.favorites, R.string.settings_short};
        int[] icons = {R.drawable.ic_ui_storage, R.drawable.ic_ui_favorites, R.drawable.ic_ui_settings};
        for (int i = 0; i < labels.length; i++) {
            int destination = i;
            boolean selected = i == section;
            int color = selected ? accent : muted;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(4), dp(5), dp(4), dp(5));
            item.setMinimumHeight(dp(60));
            item.setFocusable(true);
            item.setContentDescription(getString(i == 2 ? R.string.settings : labels[i]));
            item.setSelected(selected);
            item.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf((accent & 0x00ffffff) | 0x26000000),
                    null, surface(Color.WHITE, 4)));
            item.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(
                        View host, android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(Button.class.getName());
                }
            });
            View indicator = new View(this);
            indicator.setBackgroundColor(selected ? accent : Color.TRANSPARENT);
            indicator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(indicator, new LinearLayout.LayoutParams(dp(24), dp(2)));
            ImageView icon = new ImageView(this);
            icon.setImageResource(icons[i]);
            icon.setColorFilter(color);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
            TextView label = text(getString(labels[i]), 12, color);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, 0, 0, 0);
            label.setMaxLines(2);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(label, new LinearLayout.LayoutParams(-1, -2));
            item.setOnClickListener(v -> {
                if (section == destination && (destination != 0 || active < 0)) return;
                section = destination;
                if (destination == 0) active = -1;
                render();
                for (int j = 0; j < nav.getChildCount(); j++) {
                    LinearLayout entry = (LinearLayout) nav.getChildAt(j);
                    boolean current = j == section;
                    entry.setSelected(current);
                    entry.getChildAt(0).setBackgroundColor(current ? accent : Color.TRANSPARENT);
                    ((ImageView) entry.getChildAt(1)).setColorFilter(current ? accent : muted);
                    ((TextView) entry.getChildAt(2)).setTextColor(current ? accent : muted);
                }
                drawTabs();
            });
            nav.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
        }
        surround.addView(nav, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        root.addView(surround);
    }
    private void drawTabs() {
        tabBar.removeAllViews();
        tabStrip.setVisibility(tabs.isEmpty() ? View.GONE : View.VISIBLE);
        for (int i = 0; i < tabs.size(); i++) {
            int index = i;
            Tab tab = tabs.get(i);
            String name = tab.name();
            boolean selected = section == 0 && index == active;
            Button open = UiControls.text(this, name, selected ? accent : fg,
                    palette.panel(), accent, () -> selectTab(index));
            int fill = selected ? Appearance.blend(palette.tile(), accent, 10) : palette.panel();
            var shape = surface(fill, 6);
            shape.setStroke(dp(selected ? 2 : 1), selected ? accent : Appearance.blend(fill, muted, 38));
            open.setBackground(UiControls.ripple(this, shape, accent));
            open.setSingleLine(true);
            open.setTextSize(12 * fontScale);
            open.setPadding(dp(8), 0, dp(8), 0);
            open.setMaxWidth(dp(100));
            open.setEllipsize(android.text.TextUtils.TruncateAt.END);
            open.setContentDescription(tab.container != null ? name : String.join(" / ", tab.names));
            open.setSelected(selected);
            UiControls.longAction(open, getString(R.string.close_named_tab, name), () -> closeFolderTab(tab));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            params.setMarginEnd(dp(5));
            tabBar.addView(open, params);
            if (selected) {
                tabStrip.post(() -> open.requestRectangleOnScreen(
                        new android.graphics.Rect(0, 0, open.getWidth(), open.getHeight()), false));
            }
        }
    }

    private void selectTab(int index) {
        Tab tab = tabs.get(index);
        if (tab.archive != null) {
            openArchiveTab(tab);
            return;
        }
        if (section == 0 && active == index) return;
        active = index;
        section = 0;
        draw();
    }
    private void closeFolderTab(Tab tab) {
        int index = tabs.indexOf(tab);
        if (index < 0) return;
        Tab closed = tabs.remove(index);
        if (closed.archive != null) ArchiveTabState.remove(closed.id);
        if (closed.container != null) closed.container.close();
        if (RemoteDocumentsProvider.isRemote(closed.root) && tabs.stream().noneMatch(tabOpen ->
                RemoteDocumentsProvider.sameMount(closed.root, tabOpen.root))) {
            if (terminalSession != null && terminalSession == RemoteDocumentsProvider.ssh(closed.root)) closeNetworkTerminal();
            RemoteDocumentsProvider.release(closed.root);
        }
        if (tabs.isEmpty()) active = -1;
        else if (active > index) active--;
        else if (active == index) active = nearestFolderTab(index);
        drawTabs();
        if (section == 0) render();
    }

    private int nearestFolderTab(int index) {
        for (int i = Math.min(index, tabs.size() - 1); i < tabs.size() && i >= 0; i++) {
            if (tabs.get(i).archive == null) return i;
        }
        for (int i = Math.min(index - 1, tabs.size() - 1); i >= 0; i--) {
            if (tabs.get(i).archive == null) return i;
        }
        return -1;
    }
    private ScrollView scroll(){ScrollView s=new ScrollView(this);body.addView(s,new LinearLayout.LayoutParams(-1,0,1));return s;}
    private LinearLayout column(ScrollView scroll) {
        LinearLayout column = UiControls.column(this, 760);
        column.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(column, new ScrollView.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        return column;
    }
    private void render() {
        if (selectionTab != null) selectionTab.selecting = selectingFiles;
        rememberScroll();
        if (displayedContainer != null) displayedContainer.detach();
        displayedContainer = null;
        thumbnails.clear();
        gridAdapter = null;
        ui.removeCallbacks(refreshGrid);
        cancelSizeScan();
        visibleEntries.clear();
        selectAllButton = null;
        currentEntries = Collections.emptyList();
        generation++;
        body.removeAllViews();
        if (section == 0 && active >= 0) displayedContainer = tabs.get(active).container;
        if (displayedContainer != null) {
            displayedContainer.attach(body);
            return;
        }
        if (section == 2) settings();
        else if (section == 1) roots(true);
        else if (active < 0) roots(false);
        else browse();
    }

    private void rememberScroll() {
        if (settingsScroll != null) {
            settingsPosition = settingsScroll.getScrollY();
            settingsScroll = null;
        }
        if (prefs.getBoolean("remember_scroll", true) && displayedTab != null && gridAdapter != null) {
            displayedTab.scrollPositions.save(displayedFolder, displayedFiles, index -> gridAdapter.getItem(index).uri);
        }
        displayedFiles = null;
        displayedFolder = null;
        displayedTab = null;
    }
    private Set<String> saved(String key){return new LinkedHashSet<>(prefs.getStringSet(key,Collections.emptySet()));}
    private void save(String key,Set<String> value){prefs.edit().putStringSet(key,value).apply();}
    private String label(Uri uri){
        if (RemoteDocumentsProvider.isRemote(uri)) {
            var tab = RemoteDocumentsProvider.folderTab(uri, uri.getLastPathSegment());
            return tab.name();
        }
        try(Cursor c=getContentResolver().query(uri,new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst()&&!c.isNull(0))return c.getString(0);}catch(Exception ignored){}return uri.getLastPathSegment();}
    private void roots(boolean favorites) {
        LinearLayout page = column(scroll());
        page.setPadding(dp(12), dp(4), dp(12), dp(16));
        storageHeading(page, favorites ? R.string.favorites : R.string.storage, true);
        if (favorites) {
            addSavedFolders(page, "favorites");
            return;
        }

        var targets = new ArrayList<StorageDetailsTarget>();
        var primary = Environment.getExternalStorageDirectory();
        String primaryState = Environment.getExternalStorageState(primary);
        TextView internal = storageCard(page, getString(R.string.internal_storage), storageState(primaryState), this::openLocal);
        if (StorageVolumes.isMounted(primaryState)) targets.add(new StorageDetailsTarget(internal, primary, null));
        addRemovable(page, targets);
        loadStorageDetails(targets);
        storageCard(page, getString(R.string.disk_analysis), getString(R.string.disk_analysis_note),
                R.drawable.ic_ui_disk_analysis, this::openDiskAnalysis);

        if (tabs.stream().anyMatch(tab -> tab.container != null)) {
            storageHeading(page, R.string.storage_containers, false);
            var mounts = new ArrayList<ContainerBrowser>();
            for (int i = 0; i < tabs.size(); i++) {
                ContainerBrowser container = tabs.get(i).container;
                if (container == null || mounts.stream().anyMatch(container::sharesMount)) continue;
                mounts.add(container);
                int index = i;
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                styleCard(card);
                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                Button open = UiControls.text(this, container.mountedName(), fg, Color.TRANSPARENT,
                        accent, () -> selectTab(index));
                open.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                row.addView(open, new LinearLayout.LayoutParams(0, -2, 1));
                Button eject = UiControls.text(this, getText(R.string.container_unmount), accent,
                        Color.TRANSPARENT, accent, () -> confirmUnmount(container));
                eject.setContentDescription(getString(R.string.container_unmount_named, container.mountedName()));
                row.addView(eject, new LinearLayout.LayoutParams(-2, -2));
                card.addView(row);
                String fs = container.mountedFilesystem();
                String info = getString(container.mountedWritable() ? R.string.property_write : R.string.storage_read_only) + " · "
                        + (fs == null || fs.isBlank() || fs.equalsIgnoreCase("unknown")
                        ? getString(R.string.storage_fs_unknown) : getString(R.string.storage_filesystem, fs));
                if (container.mountedBytes() > 0) info += "\n" + getString(R.string.storage_volume_size,
                        Formatter.formatFileSize(this, container.mountedBytes()));
                TextView details = text(info, 12, muted);
                details.setPadding(dp(12), 0, dp(12), dp(8));
                card.addView(details);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
                params.bottomMargin = dp(6);
                page.addView(card, params);
            }
        }

        storageHeading(page, R.string.storage_locations, false);
        storageCard(page, getString(R.string.add), getString(R.string.storage_locations), R.drawable.ic_ui_add, this::chooseFolderSource);
        addSavedFolders(page, "roots");

        storageHeading(page, R.string.storage_network, false);
        storageCard(page, getString(R.string.network_connect), getString(R.string.network_protocols),
                R.drawable.ic_ui_network, this::chooseNetworkProtocol);
        storageCard(page, getString(R.string.ssh_title), getString(R.string.ssh_card_note), R.drawable.ic_ui_terminal,
                () -> startActivity(new Intent(this, RemoteStorageActivity.class).putExtra(RemoteStorageActivity.SSH, true)));
        storageCard(page, getString(R.string.converter), getString(R.string.converter_card_note),
                R.drawable.ic_ui_convert, () -> startActivity(new Intent(this, ConverterActivity.class)));
        storageCard(page, getString(R.string.ocr_title), getString(R.string.ocr_card_note), R.drawable.ic_ui_scan_text,
                () -> startActivity(new Intent(this, ConverterActivity.class).putExtra(ConverterActivity.OCR_ONLY, true)));
    }

    private void openDiskAnalysis() {
        var sources = new ArrayList<StorageAnalysisActivity.Target>();
        Set<Uri> folders = new LinkedHashSet<>();
        var containers = new ArrayList<ContainerBrowser>();
        for (Tab tab : tabs) {
            if (tab.archive != null) continue;
            if (tab.container != null) {
                if (containers.stream().noneMatch(tab.container::sharesMount)) {
                    containers.add(tab.container);
                    sources.add(tab.container.analysisTarget(true));
                }
                if (!tab.container.browsesContainerRoot()) sources.add(tab.container.analysisTarget(false));
            } else if (!LocalDocumentsProvider.AUTHORITY.equals(tab.current().getAuthority()) && folders.add(tab.current())) {
                Uri uri = tab.current();
                if (RemoteDocumentsProvider.isRemote(uri)) {
                    Uri networkRoot = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri));
                    if (folders.add(networkRoot)) {
                        sources.add(StorageAnalysisActivity.documents(getContentResolver(), networkRoot, label(networkRoot), this::openAnalysisObject));
                    }
                }
                String title = RemoteDocumentsProvider.isRemote(uri) ? tab.names.get(0) + " · " + tab.name() : tab.name();
                if (tab.path.size() == 1) title = tab.name();
                sources.add(StorageAnalysisActivity.documents(getContentResolver(), uri, title, this::openAnalysisObject));
            }
        }
        for (String savedFolder : saved("roots")) {
            Uri uri = Uri.parse(savedFolder);
            if (!LocalDocumentsProvider.AUTHORITY.equals(uri.getAuthority()) && folders.add(uri)) {
                sources.add(StorageAnalysisActivity.documents(getContentResolver(), uri, label(uri), this::openAnalysisObject));
            }
        }
        analysisSession = StorageAnalysisActivity.register(sources);
        startActivityForResult(new Intent(this, StorageAnalysisActivity.class)
                .putExtra(StorageAnalysisActivity.SESSION, analysisSession), DISK_ANALYSIS);
    }

    private void receiveAnalysis(int result, Intent data) {
        var source = StorageAnalysisActivity.remove(analysisSession);
        analysisSession = null;
        if (source != null && source.changed) render();
        if (result != RESULT_OK) return;
        if (source != null && source.action != null) source.action.run();
        else if (data != null && data.getData() != null) {
            openAnalysisObject(data.getData(), data.getParcelableExtra(StorageAnalysisActivity.FILE, Uri.class));
        }
    }

    private void openAnalysisObject(Uri folder, Uri file) {
        if (file == null) {
            String name = LocalDocumentsProvider.AUTHORITY.equals(folder.getAuthority())
                    && "primary".equals(DocumentsContract.getDocumentId(folder))
                    ? getString(R.string.internal_storage) : label(folder);
            openRoot(folder, name);
            return;
        }
        io.execute(() -> {
            Entry entry = new Entry();
            entry.uri = file;
            try (Cursor cursor = getContentResolver().query(file,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
                if (cursor == null || !cursor.moveToFirst()) { runOnUiThread(this::error); return; }
                entry.name = cursor.getString(0);
                entry.mime = cursor.getString(1);
                runOnUiThread(() -> { if (!isDestroyed() && !isFinishing()) open(entry); });
            } catch (RuntimeException unavailable) {
                runOnUiThread(() -> { if (!isDestroyed() && !isFinishing()) error(); });
            }
        });
    }

    private void chooseNetworkProtocol() {
        CharSequence[] labels = {networkOption("SMB / Samba", R.string.network_smb_help),
                networkOption("SFTP", R.string.network_sftp_help), networkOption("FTP / FTPS", R.string.network_ftp_help),
                networkOption("WebDAV", R.string.property_read_only), networkOption("S3", R.string.property_read_only)};
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.network_protocol), labels, (dialog, which) -> {
            if (which >= 3) {
                startActivity(new Intent(this, RemoteStorageActivity.class).putExtra("cloud", which == 3 ? "WebDAV" : "S3"));
                return;
            }
            Intent intent = which == 2 ? new Intent(this, FtpsActivity.class)
                    : new Intent(this, RemoteStorageActivity.class).putExtra(RemoteStorageActivity.SMB, which == 0);
            startActivity(intent);
        }).setNegativeButton(R.string.cancel, null).show();
    }

    private CharSequence networkOption(String protocol, int description) {
        var label = new android.text.SpannableStringBuilder(protocol).append('\n');
        int start = label.length();
        label.append(getText(description));
        label.setSpan(new android.text.style.ForegroundColorSpan(getColor(R.color.ink_secondary)),
                start, label.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new android.text.style.RelativeSizeSpan(.88f), start, label.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return label;
    }

    private void confirmUnmount(ContainerBrowser container) {
        showPrivateDialog(new CaptureProtection.DialogBuilder(this).setTitle(R.string.container_unmount)
                .setMessage(getString(R.string.container_unmount_confirm, container.mountedName()))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.container_unmount, (dialog, action) -> unmount(container)));
    }

    private void unmount(ContainerBrowser container) {
        Tab current = active >= 0 ? tabs.get(active) : null;
        int previous = active;
        for (int i = tabs.size() - 1; i >= 0; i--) {
            ContainerBrowser browser = tabs.get(i).container;
            if (browser != null && browser.dependsOn(container)) {
                tabs.remove(i);
                browser.close();
            }
        }
        active = current == null ? -1 : tabs.indexOf(current);
        if (current != null && active < 0) active = nearestFolderTab(previous);
        drawTabs();
        render();
    }

    private void storageHeading(LinearLayout page, int label, boolean title) {
        TextView heading = text(getString(label), title ? 21 : 13, title ? fg : accent);
        heading.setAccessibilityHeading(true);
        heading.setPadding(dp(2), dp(title ? 6 : 14), dp(2), dp(5));
        page.addView(heading);
    }

    private void addSavedFolders(LinearLayout page, String key) {
        List<String> locations = new ArrayList<>(saved(key));
        locations.sort(Comparator.comparing(value -> label(Uri.parse(value)), String.CASE_INSENSITIVE_ORDER));
        boolean favorite = key.equals("favorites");
        if (locations.isEmpty() && favorite) {
            storageCard(page, getString(R.string.storage), getString(R.string.favorites_empty_hint),
                    R.drawable.ic_ui_favorites, () -> {
                        section = 0;
                        active = -1;
                        draw();
                    });
        }
        for (String value : locations) {
            Uri uri = Uri.parse(value);
            if (key.equals("roots") && DocumentsContract.isTreeUri(uri)) {
                String root = DocumentsContract.getTreeDocumentId(uri).split(":", 2)[0];
                if (LocalDocumentsProvider.AUTHORITY.equals(uri.getAuthority()) && root.startsWith("removable-")
                        && StorageVolumes.root(this, root) == null) continue;
                if ("com.android.externalstorage.documents".equals(uri.getAuthority()) && !root.equals("primary")
                        && StorageVolumes.root(this, "removable-" + root) == null) continue;
            }
            String name = label(uri);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            if (favorite) styleCard(row);
            else row.setBackground(surface(palette.panel(), 6));
            Button open = UiControls.text(this, name, fg, Color.TRANSPARENT, accent, () -> openRoot(uri, name));
            open.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            if (favorite) {
                open.setTextSize(16 * fontScale);
                open.setMaxLines(2);
                open.setEllipsize(android.text.TextUtils.TruncateAt.END);
                open.setMinHeight(dp(60));
                open.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_ui_folder, 0, R.drawable.ic_ui_next, 0);
                open.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(accent));
                open.setCompoundDrawablePadding(dp(12));
            }
            row.addView(open, new LinearLayout.LayoutParams(0, -2, 1));
            Button menu = control("⋮", R.string.remove, () -> UiControls.menu(new CaptureProtection.DialogBuilder(this),
                    new int[]{R.string.remove}, (dialog, action) -> {
                        Set<String> updated = saved(key);
                        updated.remove(value);
                        save(key, updated);
                        render();
                    }).setTitle(name).show());
            menu.setContentDescription(getString(R.string.remove) + " " + name);
            row.addView(menu, new LinearLayout.LayoutParams(dp(48), -2));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = dp(favorite ? 0 : 4);
            if (favorite) params.bottomMargin = dp(6);
            page.addView(row, params);
        }
    }

    private TextView storageCard(LinearLayout page, String title, String state, Runnable action) {
        return storageCard(page, title, state, 0, action);
    }

    private TextView storageCard(LinearLayout page, String title, String state, int icon, Runnable action) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(2), dp(12), dp(9));
        styleCard(card);
        Button open = UiControls.text(this, title, fg, Color.TRANSPARENT, accent, action);
        open.setPadding(0, 0, 0, 0);
        open.setTextSize(16 * fontScale);
        open.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        open.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, R.drawable.ic_ui_next, 0);
        open.setCompoundDrawablePadding(dp(10));
        open.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(accent));
        card.addView(open);
        TextView detail = text(state, 12, muted);
        detail.setPadding(0, 0, 0, 0);
        card.addView(detail);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(6);
        page.addView(card, params);
        return detail;
    }

    private record StorageDetailsTarget(TextView state, java.io.File path, String uuid) {}

    private void loadStorageDetails(List<StorageDetailsTarget> targets) {
        if (targets.isEmpty()) return;
        int token = generation;
        sizeWorker.execute(() -> {
            MountInfo mounts = null;
            try (var reader = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("/proc/self/mountinfo"))) {
                mounts = MountInfo.read(reader);
            } catch (java.io.IOException | SecurityException unavailable) {
                // Some mount namespaces do not expose filesystem details to applications.
            }
            for (var target : targets) {
                MountInfo.Type type = mounts == null ? null : mounts.lookup(target.path().getPath(), target.uuid());
                long total = 0, free = 0, available = 0;
                try {
                    var stats = new StatFs(target.path().getPath());
                    total = Math.max(0, stats.getTotalBytes());
                    free = Math.min(total, Math.max(0, stats.getFreeBytes()));
                    available = Math.min(free, Math.max(0, stats.getAvailableBytes()));
                } catch (RuntimeException unavailable) {
                    // The volume may have disconnected while the page was loading.
                }
                long capacity = total, unused = free, accessible = available;
                runOnUiThread(() -> {
                    if (generation == token && !isDestroyed()) {
                        showStorageDetails(target.state(), type, capacity, unused, accessible);
                    }
                });
            }
        });
    }

    private void showStorageDetails(TextView state, MountInfo.Type type, long capacity, long free, long available) {
        LinearLayout card = (LinearLayout) state.getParent();
        String filesystem = type == null ? getString(R.string.storage_fs_unknown)
                : getString(type.accessLayer() ? R.string.storage_access_layer : R.string.storage_filesystem, type.name());
        state.setText(state.getText() + " · " + filesystem);
        if (capacity > 0) {
            long used = capacity - free;
            var usage = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            usage.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
            usage.setProgress((int) Math.round(100.0 * used / capacity));
            usage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            var line = new LinearLayout.LayoutParams(-1, dp(5));
            line.topMargin = dp(6);
            line.bottomMargin = dp(4);
            card.addView(usage, line);
            TextView capacityText = text(getString(R.string.storage_summary, Formatter.formatFileSize(this, capacity),
                    Formatter.formatFileSize(this, free), Formatter.formatFileSize(this, used)), 12, fg);
            capacityText.setPadding(0, 0, 0, 0);
            card.addView(capacityText);
            if (available != free) {
                TextView appSpace = text(getString(R.string.storage_app_available,
                        Formatter.formatFileSize(this, available)), 12, muted);
                appSpace.setPadding(0, 0, 0, 0);
                card.addView(appSpace);
            }
        } else {
            state.setText(state.getText() + " · " + getString(R.string.storage_unavailable));
        }
    }
    private void pickFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, PICK);
        } catch (RuntimeException unavailable) {
            error();
        }
    }

    private void chooseFolderSource() {
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.add),
                new int[]{R.string.folder_source_local, R.string.folder_source_system}, (dialog, choice) -> {
                    if (choice == 0) chooseLocalFolder();
                    else pickFolder();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void chooseLocalFolder() {
        if (!Environment.isExternalStorageManager()) {
            new CaptureProtection.DialogBuilder(this).setTitle(R.string.storage_permission_title).setMessage(R.string.storage_permission_message)
                    .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, (dialog, which) -> {
                        requestedFolderPicker = true;
                        try {
                            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (RuntimeException failure) { requestedFolderPicker = false; error(); }
                    }).show();
            return;
        }
        var volumes = new ArrayList<StorageRequest>();
        volumes.add(new StorageRequest("primary", getString(R.string.internal_storage)));
        for (var volume : StorageVolumes.removable(this)) {
            if (volume.mounted() && volume.id() != null && volume.directory() != null) {
                volumes.add(new StorageRequest(volume.id(), volume.name()));
            }
        }
        if (volumes.size() == 1) showLocalFolderPicker(volumes.get(0));
        else UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.storage),
                volumes.stream().map(StorageRequest::name).toArray(String[]::new),
                (dialog, which) -> showLocalFolderPicker(volumes.get(which))).setNegativeButton(R.string.cancel, null).show();
    }

    private void showLocalFolderPicker(StorageRequest volume) {
        Uri tree = DocumentsContract.buildTreeDocumentUri(LocalDocumentsProvider.AUTHORITY, volume.id());
        new LocalFolderPicker(this, io, tree, volume.name(), (id, name) -> {
            Uri selected = DocumentsContract.buildTreeDocumentUri(LocalDocumentsProvider.AUTHORITY, id);
            Uri folder = DocumentsContract.buildDocumentUriUsingTree(selected, id);
            Set<String> added = saved("roots");
            added.add(folder.toString());
            save("roots", added);
            openRoot(folder, name);
        }).show();
    }

    private String storageState(String state) {
        int label = switch (state) {
            case Environment.MEDIA_MOUNTED -> R.string.storage_connected;
            case Environment.MEDIA_MOUNTED_READ_ONLY -> R.string.storage_read_only;
            case Environment.MEDIA_CHECKING -> R.string.storage_checking;
            case Environment.MEDIA_EJECTING -> R.string.storage_ejecting;
            case Environment.MEDIA_NOFS -> R.string.storage_no_fs;
            case Environment.MEDIA_UNMOUNTABLE -> R.string.storage_unmountable;
            case Environment.MEDIA_REMOVED -> R.string.storage_removed;
            case Environment.MEDIA_BAD_REMOVAL -> R.string.storage_bad_removal;
            case Environment.MEDIA_SHARED -> R.string.storage_shared;
            case Environment.MEDIA_UNMOUNTED -> R.string.storage_not_mounted;
            default -> R.string.storage_state_unknown;
        };
        String detail = getString(label);
        if (StorageVolumes.isMounted(state) && !Environment.isExternalStorageManager()) {
            detail += " · " + getString(R.string.storage_permission_title);
        }
        return detail;
    }

    private void addRemovable(LinearLayout list, List<StorageDetailsTarget> targets) {
        for (StorageVolumes.Volume volume : StorageVolumes.removable(this)) {
            if (!volume.mounted() || volume.directory() == null) continue;
            String title = volume.name();
            TextView state = storageCard(list, title, storageState(volume.state()), () -> {
                if (volume.id() == null || !volume.mounted()) pickFolder();
                else openStorage(new StorageRequest(volume.id(), title));
            });
            if (volume.mounted() && volume.directory() != null) {
                targets.add(new StorageDetailsTarget(state, volume.directory(), volume.uuid()));
            }
        }
    }
    private void openLocal(){
        openStorage(new StorageRequest("primary", getString(R.string.internal_storage)));
    }

    private void openStorage(StorageRequest storage){
        if(!android.os.Environment.isExternalStorageManager()){
            new CaptureProtection.DialogBuilder(this).setTitle(R.string.storage_permission_title).setMessage(R.string.storage_permission_message).setNegativeButton(R.string.cancel,null).setPositiveButton(R.string.ok,(d,w)->{
                requestedStorage=storage;
                try{startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+getPackageName())));}catch(Exception ex){requestedStorage=null;error();}
            }).show();return;
        }
        java.io.File directory = StorageVolumes.root(this, storage.id());
        if (directory == null || !directory.canRead()) {
            new CaptureProtection.DialogBuilder(this).setMessage(R.string.storage_direct_unavailable)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.add, (dialog, which) -> pickFolder()).show();
            return;
        }
        Uri tree = DocumentsContract.buildTreeDocumentUri(LocalDocumentsProvider.AUTHORITY, storage.id());
        openRoot(DocumentsContract.buildDocumentUriUsingTree(tree, storage.id()), storage.name());
    }
    @Override protected void onResume(){super.onResume();Uri resultFolder=getIntent().getParcelableExtra(OPEN_FOLDER,Uri.class);if(resultFolder!=null){getIntent().removeExtra(OPEN_FOLDER);openRoot(resultFolder,label(resultFolder));}if(section==0&&active<0)render();if(gridAdapter!=null)gridAdapter.notifyDataSetChanged();if(displayedContainer!=null)displayedContainer.refreshThumbnails();if(requestedStorage!=null){StorageRequest request=requestedStorage;requestedStorage=null;if(android.os.Environment.isExternalStorageManager())openStorage(request);}if(requestedFolderPicker){requestedFolderPicker=false;if(Environment.isExternalStorageManager())chooseLocalFolder();}}
    @android.annotation.SuppressLint("WrongConstant") @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request==PICK_CONTAINER_FILE){receiveContainerFile(result,data);return;}if(request==OPEN_ARCHIVE_TAB){receiveArchiveTab(result,data);return;}if(request==DISK_ANALYSIS){receiveAnalysis(result,data);return;}if(request==PICK_EXPORT){receiveExport(result,data);return;}if(request==PICK_BATCH_EXPORT){receiveBatchDestination(result,data);return;}if(request==PICK_KEYFILES){receiveKeyfiles(result,data);return;}if(request==PICK&&result==RESULT_OK&&data!=null&&data.getData()!=null){Uri tree=data.getData();try{int flags=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);getContentResolver().takePersistableUriPermission(tree,flags);Uri doc=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));Set<String> a=saved("roots");a.add(doc.toString());save("roots",a);openRoot(doc,label(doc));}catch(Exception e){error();}}}
    static final String OPEN_FOLDER = "open_result_folder";

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    private void closeNetworkTerminal() {
        if (networkTerminal != null) networkTerminal.close();
        networkTerminal = null;
        terminalSession = null;
    }

    private void openNetworkTerminal(Tab tab, com.jcraft.jsch.Session session) {
        if (!session.isConnected()) { error(); return; }
        if (terminalSession != session || networkTerminal == null || networkTerminal.ended()) {
            closeNetworkTerminal();
            terminalSession = session;
            networkTerminal = new SshTerminal(this, session, tab.names.get(0));
        } else networkTerminal.show();
    }

    private void openRoot(Uri u,String name){tabs.add(RemoteDocumentsProvider.folderTab(u,name));active=tabs.size()-1;section=0;draw();}
    private void browse(){
        Tab t = tabs.get(active);
        selectionTab = t;
        selection = t.selection;
        selectingFiles = t.selecting;
        if (!t.current().equals(t.selectionFolder)) {
            selection.clear();
            selectingFiles = t.selecting = false;
            t.selectionFolder = t.current();
        }
        addFolderToolbars(t);
        if(!t.current().equals(t.searchFolder)){t.filter=0;t.searchFolder=t.current();}
        LinearLayout searchRow=new LinearLayout(this);searchRow.setGravity(Gravity.CENTER_VERTICAL);searchRow.setBackgroundColor(palette.panel());
        Button search = UiControls.searchButton(this, palette, () -> chooseRecursiveSearch(t));
        searchRow.addView(search,new LinearLayout.LayoutParams(0,dp(52),1));
        searchRow.addView(control("⇅", R.string.sort, () -> chooseFolderSort(t)));
        Button filterButton = control("≡", R.string.filter_label, () ->
                FileViewOptions.filter(this, palette, false, t.filter, value -> { t.filter = value; render(); }));
        FileViewOptions.filterState(filterButton, t.filter, palette);
        searchRow.addView(filterButton);
        searchRow.addView(control("▦", R.string.view_mode, this::chooseDisplayMode));
        body.addView(searchRow);
        FrameLayout results=new FrameLayout(this);body.addView(results,new LinearLayout.LayoutParams(-1,0,1));results.addView(text(getString(R.string.loading),15,muted));int token=generation;Uri current=t.current();ArrayList<Entry> shown=new ArrayList<>();boolean[] ready={false};
        Runnable update=()->{if(!ready[0])return;showFiltered(results,t,shown);};
        String order = t.sort == null ? prefs.getString("sort", "name") : t.sort;
        boolean descending = t.sort == null ? prefs.getBoolean("desc", false) : t.descending;
        io.execute(()->{ArrayList<Entry> entries=load(current, order, descending);runOnUiThread(()->{if(token!=generation||isFinishing()||isDestroyed())return;shown.addAll(entries);ready[0]=true;update.run();measureFolders(shown,token,order,descending,update);});});}
    private void chooseFolderSort() { chooseFolderSort(null); }

    private void chooseFolderSort(Tab tab) {
        String[] keys = {"name", "size", "date", "type"};
        boolean override = tab != null && tab.sort != null;
        int field = Arrays.asList(keys).indexOf(override ? tab.sort : prefs.getString("sort", "name"));
        boolean descending = override ? tab.descending : prefs.getBoolean("desc", false);
        FileViewOptions.sort(this, palette, false, FileViewOptions.SORT_FIELDS, field, descending, which -> {
            if (tab == null) {
                prefs.edit().putString("sort", keys[which / 2]).putBoolean("desc", which % 2 == 1).apply();
            } else {
                tab.sort = keys[which / 2];
                tab.descending = which % 2 == 1;
            }
            render();
        });
    }
    private void showFiltered(FrameLayout results, Tab tab, ArrayList<Entry> entries) {
        currentEntries = entries;
        visibleEntries.clear();
        for (Entry entry : entries) {
            if (matchesFilter(entry, tab.filter)) {
                visibleEntries.add(entry);
            }
        }
        updateSelectAllButton();
        if (visibleEntries.isEmpty()) {
            displayedFiles = null;
            gridAdapter = null;
            results.removeAllViews();
            results.addView(text(getString(entries.isEmpty() ? R.string.no_items : R.string.no_matches), 15, muted));
            return;
        }
        boolean tiles = useGrid(entries);
        View currentView = results.getChildAt(0);
        if (gridAdapter == null || tiles != (currentView instanceof GridView)) {
            AbsListView files;
            if (tiles) {
                GridView grid = new AdaptiveFileGrid(this, 112);
                grid.setHorizontalSpacing(dp(2));
                grid.setVerticalSpacing(dp(2));
                grid.setPadding(dp(2), dp(2), dp(2), dp(2));
                grid.setClipToPadding(false);
                files = grid;
            } else {
                ListView list = new ListView(this);
                list.setDivider(new android.graphics.drawable.ColorDrawable(palette.panel()));
                list.setDividerHeight(dp(1));
                list.setItemsCanFocus(true);
                files = list;
            }
            int tileColor = tiles ? palette.tile() : palette.background();
            gridAdapter = new FileGridAdapter<>(this, fg, muted, accent, tileColor,
                    !tiles, fontScale, boldText, this::visibleName, this::entrySummary, entry -> entry.mime, entry -> entry.dir,
                    entry -> selection.containsKey(entry.uri), this::setSelected,
                    entry -> {
                        if (tiles && selectingFiles) {
                            setSelected(entry, !selection.containsKey(entry.uri));
                            refreshGrid.run();
                        } else {
                            openEntry(tab, entry);
                        }
                    }, entry -> entryMenu(tab, entry),
                    (image, entry) -> thumbnails.bind(image, entry.uri, entry.mime, entry.date, entry.size));
            files.setAdapter(gridAdapter);
            results.removeAllViews();
            results.addView(files, new FrameLayout.LayoutParams(-1, -1));
            gridAdapter.submit(visibleEntries);
            displayedFiles = files;
            displayedTab = tab;
            displayedFolder = tab.current();
            if (prefs.getBoolean("remember_scroll", true)) {
                tab.scrollPositions.restore(displayedFolder, files, index -> gridAdapter.getItem(index).uri);
            }
            return;
        }
        gridAdapter.submit(visibleEntries);
    }

    private static boolean matchesFilter(Entry entry, int filter) {
        return FileViewOptions.matches(filter, entry.dir, entry.mime);
    }

    private boolean useGrid(List<Entry> entries) {
        int mode = prefs.getInt("display_mode", 0);
        if (mode != 0) return mode == 2;
        int photoCount = 0;
        for (Entry entry : entries) if (matchesFilter(entry, 2)) photoCount++;
        return photoCount >= 6 && photoCount >= (entries.size() + 1) / 2;
    }

    private void chooseDisplayMode() {
        FileViewOptions.display(this, palette, false, prefs.getInt("display_mode", 0), choice -> {
            prefs.edit().putInt("display_mode", choice).apply();
            render();
        });
    }

    private String visibleName(Entry entry) {
        if (!entry.dir && !prefs.getBoolean("extensions", true)) {
            int dot = entry.name.lastIndexOf('.');
            if (dot > 0) return entry.name.substring(0, dot);
        }
        return entry.name;
    }

    private void setSelected(Entry entry, boolean checked) {
        if (checked) {
            selectingFiles = true;
            selection.put(entry.uri, entry);
        }
        else selection.remove(entry.uri);
        selectionBar();
    }

    private void openEntry(Tab tab, Entry entry) {
        if (entry.dir) {
            tab.path.add(entry.uri);
            tab.names.add(entry.name);
            draw();
        } else {
            open(entry);
        }
    }

    private ArrayList<Entry> load(Uri directory, String sort, boolean descending) {
        boolean hidden = prefs.getBoolean("hidden", true);
        boolean hiddenFolders = prefs.getBoolean("hidden_folders", hidden);
        boolean hiddenFiles = prefs.getBoolean("hidden_files", hidden);
        var entries = new ArrayList<Entry>();
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_FLAGS};
        try {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(directory, DocumentsContract.getDocumentId(directory));
            try (Cursor cursor = getContentResolver().query(children, columns, null, null, null)) {
                while (cursor != null && cursor.moveToNext()) {
                    String name = cursor.getString(1);
                    String mime = cursor.getString(2);
                    boolean folder = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                    if (name == null || (name.startsWith(".") && !(folder ? hiddenFolders : hiddenFiles))) continue;
                    Entry entry = new Entry();
                    entry.uri = DocumentsContract.buildDocumentUriUsingTree(directory, cursor.getString(0));
                    entry.name = name;
                    entry.dir = folder;
                    entry.mime = folder ? mime : FileTypes.mime(name, mime);
                    entry.size = cursor.isNull(3) ? -1 : cursor.getLong(3);
                    entry.date = cursor.isNull(4) ? 0 : cursor.getLong(4);
                    entry.flags = cursor.isNull(5) ? 0 : cursor.getInt(5);
                    entries.add(entry);
                }
            }
        } catch (Exception failure) {
            runOnUiThread(this::error);
        }
        Comparator<Entry> order = switch (sort) {
            case "size" -> Comparator.comparingLong(entry -> entry.size);
            case "date" -> Comparator.comparingLong(entry -> entry.date);
            case "type" -> Comparator.comparing(entry -> Objects.toString(entry.mime, ""));
            default -> Comparator.comparing(entry -> entry.name.toLowerCase(Locale.ROOT));
        };
        entries.sort(Comparator.comparing((Entry entry) -> !entry.dir).thenComparing(descending ? order.reversed() : order));
        return entries;
    }

    private void cancelSizeScan() {
        if (sizeScan != null) {
            sizeScan.cancel();
            sizeScan = null;
        }
    }

    private void measureFolders(ArrayList<Entry> entries, int token, String sort, boolean descending, Runnable rebuild) {
        ArrayList<Entry> folders = new ArrayList<>();
        for (Entry entry : entries) if (entry.dir) folders.add(entry);
        if (folders.isEmpty()) return;
        CancellationSignal cancel = new CancellationSignal();
        sizeScan = cancel;
        sizeWorker.execute(() -> {
            FolderSizes.Budget budget = new FolderSizes.Budget(50_000);
            try {
                for (Entry folder : folders) {
                    cancel.throwIfCanceled();
                    FolderSizes.Result size = FolderSizes.measure(getContentResolver(), folder.uri, budget, cancel);
                    runOnUiThread(() -> {
                        if (cancel.isCanceled() || token != generation || isDestroyed()) return;
                        folder.folderSize = size;
                        if (folder.uri.equals(propertyFolderUri) && propertyFolderDetails != null) {
                            propertyFolderDetails.update(size);
                        }
                        if (gridAdapter != null && !ui.hasCallbacks(refreshGrid)) {
                            ui.postDelayed(refreshGrid, 150);
                        }
                    });
                }
            } catch (OperationCanceledException stopped) {
                return;
            }
            runOnUiThread(() -> {
                if (cancel.isCanceled() || token != generation || isDestroyed()) return;
                if (!sort.equals("size")) return;
                Comparator<Entry> bySize = Comparator.comparingLong(entry -> entry.dir
                        ? entry.folderSize.state() == FolderSizes.State.EXACT ? entry.folderSize.bytes() : -1
                        : entry.size);
                if (descending) bySize = bySize.reversed();
                entries.sort(Comparator.comparing((Entry entry) -> !entry.dir)
                        .thenComparing(entry -> entry.dir
                                ? entry.folderSize.state() != FolderSizes.State.EXACT : entry.size < 0)
                        .thenComparing(bySize));
                rebuild.run();
            });
        });
    }

    private String folderSizeLabel(FolderSizes.Result size) {
        return FolderSizes.label(this, size);
    }

    private String entrySummary(Entry entry) {
        String size = entry.dir ? folderSizeLabel(entry.folderSize)
                : entry.size < 0 ? getString(R.string.unknown) : Formatter.formatFileSize(this, entry.size);
        String description = entry.dir ? getString(R.string.folder) + " · " + size : size;
        if (entry.date <= 0) return description;
        return description + " · " + android.text.format.DateFormat.getDateFormat(this).format(new Date(entry.date));
    }

    private void addFolderToolbars(Tab tab) {
        FrameLayout toolbarSlot = new FrameLayout(this);
        folderToolbar = new LinearLayout(this);
        folderToolbar.addView(control("←", R.string.back, this::up));
        TextView path = text(tab.name(), 17, fg);
        path.setSingleLine(true);
        folderToolbar.addView(path, new LinearLayout.LayoutParams(0, -2, 1));
        var ssh = RemoteDocumentsProvider.ssh(tab.root);
        if (ssh != null) folderToolbar.addView(control(">_", R.string.ssh_terminal, () -> openNetworkTerminal(tab, ssh)));
        folderToolbar.addView(control("+", R.string.create_menu, () -> createMenu(tab)));
        folderToolbar.addView(control("⋮", R.string.folder_actions, () -> folderMenu(tab)));
        toolbarSlot.addView(folderToolbar, new FrameLayout.LayoutParams(-1, -2));

        selectionSummary = actionSummary("");
        selectionSummary.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        selectionSummary.setGravity(Gravity.CENTER);
        selectionSummary.setPadding(dp(2), 0, dp(2), 0);
        selectionToolbar = actionBar();
        selectionToolbar.addView(selectionSummary, new LinearLayout.LayoutParams(0, -2, 1));
        selectAllButton = control("select_all", R.string.select_all, this::toggleSelectAll);
        copySelectionButton = control("copy", R.string.copy_selected, () -> {
            moveSource = null;
            clipboard.clear();
            clipboard.addAll(selection.values());
            selection.clear();
            render();
        });
        pasteSelectionButton = control("paste", R.string.paste_action, this::paste);
        UiControls.longAction(pasteSelectionButton, getString(R.string.duplicate_item), () -> paste(true));
        deleteSelectionButton = control("delete", R.string.delete, this::confirmBatchDelete);
        renameSelectionButton = control("rename", R.string.rename, this::renameSelection);
        archiveSelectionButton = control("archive", R.string.archive_create, this::createArchive);
        shareSelectionButton = control("share", R.string.share_item, this::shareSelection);
        moreSelectionButton = control("⋮", R.string.folder_actions, () -> selectionActions(tab));
        List<Button> actions = List.of(selectAllButton, copySelectionButton, pasteSelectionButton,
                deleteSelectionButton, renameSelectionButton, archiveSelectionButton, shareSelectionButton, moreSelectionButton);
        for (Button action : actions) {
            centerSelectionIcon(action);
            selectionToolbar.addView(action, new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        toolbarSlot.addView(selectionToolbar, new FrameLayout.LayoutParams(-1, -2));
        body.addView(toolbarSlot);

        clipboardSummary = actionSummary("");
        clipboardControls = actionBar(clipboardSummary);
        pasteButton = control("paste", R.string.ok, this::paste);
        UiControls.longAction(pasteButton, getString(R.string.duplicate_item), () -> paste(true));
        clipboardControls.addView(pasteButton);
        clearClipboardButton = control("×", R.string.clear_clipboard, () -> {
            clipboard.clear();
            moveSource = null;
            render();
        });
        clipboardControls.addView(clearClipboardButton);
        body.addView(clipboardControls);
        selectionBar();
    }

    private void selectionBar() {
        // Measure both toolbars in the same slot, including the hidden one.
        folderToolbar.setVisibility(selectingFiles ? View.INVISIBLE : View.VISIBLE);
        selectionToolbar.setVisibility(selectingFiles ? View.VISIBLE : View.INVISIBLE);
        String selectedLabel = getString(R.string.container_selected_count, selection.size());
        selectionSummary.setText(java.text.NumberFormat.getIntegerInstance().format(selection.size()));
        selectionSummary.setContentDescription(selectedLabel);
        selectionSummary.setTooltipText(selectedLabel);
        updateSelectAllButton();
        UiControls.describe(copySelectionButton, getString(R.string.copy_selected, selection.size()));
        copySelectionButton.setEnabled(!copying && !selection.isEmpty());
        deleteSelectionButton.setEnabled(!copying && selection.values().stream()
                .anyMatch(entry -> supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_DELETE)));
        renameSelectionButton.setEnabled(!copying && renameableSelection() != null);
        archiveSelectionButton.setEnabled(!copying && !writingZip && !selection.isEmpty());
        shareSelectionButton.setEnabled(!copying && !selection.isEmpty());
        UiControls.describe(moreSelectionButton, getString(R.string.selection_actions, selection.size()));
        moreSelectionButton.setEnabled(!copying);

        clipboardControls.setVisibility(clipboard.isEmpty() ? View.GONE : View.VISIBLE);
        String label = getString(moveSource == null ? R.string.paste_count : R.string.move_here, clipboard.size());
        clipboardSummary.setText(label);
        UiControls.describe(pasteSelectionButton, clipboard.isEmpty() ? getString(R.string.paste_action) : label);
        pasteSelectionButton.setEnabled(!copying && !clipboard.isEmpty());
        UiControls.describe(pasteButton, label);
        pasteButton.setEnabled(!copying);
        pasteButton.setVisibility(selectingFiles ? View.GONE : View.VISIBLE);
        clearClipboardButton.setEnabled(!copying);
    }

    private void centerSelectionIcon(Button action) {
        var icon = action.getCompoundDrawablesRelative()[0];
        if (icon == null) return;
        action.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        action.setCompoundDrawablesRelativeWithIntrinsicBounds(null, icon, null, null);
        int inset = Math.max(0, (dp(48) - icon.getIntrinsicHeight()) / 2);
        action.setPadding(0, inset, 0, 0);
    }

    private TextView actionSummary(String label) {
        TextView summary = text(label, 13, muted);
        summary.setPadding(dp(12), 0, 0, 0);
        summary.setSingleLine(true);
        summary.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return summary;
    }

    private LinearLayout actionBar(TextView summary) {
        LinearLayout bar = actionBar();
        bar.addView(summary, new LinearLayout.LayoutParams(0, -2, 1));
        return bar;
    }

    private LinearLayout actionBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(palette.panel());
        return bar;
    }
    private DocumentTree.Node node(Entry entry) {
        return new DocumentTree.Node(entry.uri, entry.name, entry.mime, entry.date, entry.dir);
    }

    private enum ArchiveFormat {
        ZIP("ZIP", ".zip", "application/zip"),
        PROTECTED_ZIP("ZIP AES-256", ".zip", "application/zip"),
        SEVEN_Z("7z", ".7z", "application/x-7z-compressed"),
        RAR("RAR (Store)", ".rar", "application/vnd.rar"),
        TAR("TAR", ".tar", "application/x-tar"),
        TAR_GZIP("TAR.GZ", ".tar.gz", "application/gzip");

        final String title, suffix, mime;
        ArchiveFormat(String title, String suffix, String mime) {
            this.title = title;
            this.suffix = suffix;
            this.mime = mime;
        }
    }

    private record ArchiveSource(String path, DocumentTree.Node node, ZipWriter.Source source) {}

    private List<ArchiveSource> archiveItems(List<DocumentTree.Node> sources,
            java.util.function.BooleanSupplier cancelled) throws java.io.IOException {
        ContentResolver resolver = getApplicationContext().getContentResolver();
        List<DocumentTree.Item> snapshot = DocumentTree.snapshot(resolver, sources, cancelled);
        ArrayList<ArchiveSource> files = new ArrayList<>(snapshot.size());
        for (DocumentTree.Item item : snapshot) {
            DocumentTree.Node node = item.node();
            String path = (item.parent() < 0 ? "" : files.get(item.parent()).path()) + node.name();
            files.add(new ArchiveSource(node.directory() ? path + "/" : path, node,
                    node.directory() ? null : () -> resolver.openInputStream(node.uri())));
        }
        return files;
    }

    private void createArchive() {
        if (active < 0 || selection.isEmpty() || writingZip) return;
        Uri parent = tabs.get(active).current();
        List<DocumentTree.Node> sources = selection.values().stream().map(this::node).toList();
        ArchiveFormat[] formats = ArchiveFormat.values();
        String[] labels = Arrays.stream(formats).map(format -> switch (format) {
            case PROTECTED_ZIP -> getString(R.string.archive_zip_aes);
            case RAR -> getString(R.string.archive_rar_store);
            default -> format.title;
        }).toArray(String[]::new);
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.archive_formats), labels,
                (dialog, which) -> nameArchive(parent, sources, formats[which]))
                .setNegativeButton(R.string.cancel, null).show();
    }

    private void nameArchive(Uri parent, List<DocumentTree.Node> sources, ArchiveFormat format) {
        EditText nameInput = new EditText(this);
        nameInput.setSingleLine(true);
        nameInput.setHint(R.string.zip_name);
        nameInput.setText(getString(R.string.archive_name_default) + format.suffix);
        nameInput.setSelectAllOnFocus(true);
        AlertDialog dialog = new CaptureProtection.DialogBuilder(this).setTitle(R.string.archive_create).setView(nameInput)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = nameInput.getText().toString().trim();
            if (!ZipWriter.validName(name)) {
                nameInput.setError(getString(R.string.zip_bad_name));
                return;
            }
            if (!name.toLowerCase(Locale.ROOT).endsWith(format.suffix)) name += format.suffix;
            dialog.dismiss();
            if (format == ArchiveFormat.PROTECTED_ZIP) askNewZipPassword(parent, name, sources);
            else writeArchive(parent, name, sources, format, null);
        });
    }

    private void askNewZipPassword(Uri parent, String name, List<DocumentTree.Node> sources) {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(24), 0, dp(24), 0);
        EditText password = newArchivePasswordField(R.string.archive_password);
        EditText confirmation = newArchivePasswordField(R.string.archive_password_confirm);
        fields.addView(password);
        fields.addView(confirmation);
        AlertDialog dialog = new CaptureProtection.DialogBuilder(this).setTitle(R.string.archive_zip_aes)
                .setMessage(R.string.archive_zip_aes_notice).setView(fields)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null).create();
        dialog.setOnDismissListener(unused -> {
            password.getText().clear();
            confirmation.getText().clear();
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            var text = password.getText();
            if (text.length() == 0 || android.text.TextUtils.indexOf(text, '\0') >= 0) {
                password.setError(getString(R.string.archive_password_required));
                return;
            }
            if (!android.text.TextUtils.equals(text, confirmation.getText())) {
                confirmation.setError(getString(R.string.archive_password_mismatch));
                return;
            }
            char[] secret = new char[text.length()];
            text.getChars(0, text.length(), secret, 0);
            dialog.dismiss();
            writeArchive(parent, name, sources, ArchiveFormat.PROTECTED_ZIP, secret);
        });
    }

    private EditText newArchivePasswordField(int hint) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setHint(hint);
        return input;
    }

    private long archiveSize(Uri uri) throws java.io.IOException {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst() || cursor.isNull(0) || cursor.getLong(0) < 0)
                throw new java.io.IOException("The provider did not report a size for this TAR source");
            return cursor.getLong(0);
        }
    }

    private void writeArchive(Uri parent, String name, List<DocumentTree.Node> sources, ArchiveFormat format, char[] password) {
        if (writingZip) {
            if (password != null) Arrays.fill(password, '\0');
            return;
        }
        writingZip = true;
        selectionBar();
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        var progress = new ConversionProgress(this, R.string.archive_create, name, "", cancelled);
        io.execute(() -> {
            Uri created = null;
            boolean complete = false;
            boolean partial = false;
            try {
                if (cancelled.get()) throw new java.io.IOException("Cancelled");
                List<ArchiveSource> files = archiveItems(sources, cancelled::get);
                List<TarWriter.Item> sizedEntries = new ArrayList<>(files.size());
                if (format == ArchiveFormat.TAR || format == ArchiveFormat.TAR_GZIP || format == ArchiveFormat.PROTECTED_ZIP
                        || format == ArchiveFormat.RAR) {
                    for (ArchiveSource file : files) {
                        if (cancelled.get()) throw new java.io.IOException("Cancelled");
                        long size = file.node().directory() ? 0 : archiveSize(file.node().uri());
                        sizedEntries.add(new TarWriter.Item(file.path(), file.node().modified(), size, file.source()));
                    }
                }
                runOnUiThread(() -> { if (!cancelled.get()) progress.update(new FileConverter.Progress(R.string.conversion_writing, 0, 0, 0)); });
                created = DocumentsContract.createDocument(getContentResolver(), parent, format.mime, name);
                if (created == null) throw new java.io.IOException("Archive could not be created");
                if (format == ArchiveFormat.SEVEN_Z || format == ArchiveFormat.RAR) {
                    var descriptor = getContentResolver().openFileDescriptor(created, "rw");
                    if (descriptor == null) throw new java.io.IOException("Cannot open 7z output");
                    try (var output = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor)) {
                        var channel = output.getChannel();
                        channel.truncate(0);
                        if (format == ArchiveFormat.SEVEN_Z) {
                            SevenZArchive.write(channel, files.stream().map(file -> new SevenZArchive.Item(
                                    file.path(), file.node().modified(), file.source())).toList(), cancelled::get);
                        } else {
                            ZipWriter.validate(files.stream().map(file -> new ZipWriter.Item(file.path(),
                                    file.node().modified(), file.source())).toList(), cancelled::get);
                            var writer = new RarWriter(channel);
                            for (TarWriter.Item item : sizedEntries) {
                                RemoteStorage.checkCancelled(cancelled::get);
                                boolean directory = item.source() == null;
                                try (var input = directory ? java.io.InputStream.nullInputStream() : item.source().open()) {
                                    if (input == null) throw new java.io.IOException("Missing RAR source");
                                    writer.put(new StreamArchive.Entry(item.path(), item.size(), item.modified(), directory),
                                            input, cancelled::get);
                                }
                            }
                            writer.finish();
                        }
                        if (RemoteDocumentsProvider.isRemote(created)) descriptor.getFileDescriptor().sync();
                    }
                } else if (format == ArchiveFormat.PROTECTED_ZIP) {
                    try (ParcelFileDescriptor output = getContentResolver().openFileDescriptor(created, "w")) {
                        if (output == null) throw new java.io.IOException("Cannot write protected ZIP");
                        NativeArchive.writeProtectedZip(output.getFd(), sizedEntries, password, cancelled::get);
                        if (RemoteDocumentsProvider.isRemote(created)) output.getFileDescriptor().sync();
                    }
                } else try (java.io.OutputStream output = RemoteDocumentsProvider.openOutput(getContentResolver(), created, "w")) {
                    if (output == null) throw new java.io.IOException("Cannot write archive");
                    if (format == ArchiveFormat.ZIP) {
                        ZipWriter.write(output, files.stream().map(file -> new ZipWriter.Item(
                                file.path(), file.node().modified(), file.source())).toList(), cancelled::get);
                    } else {
                        TarWriter.write(output, sizedEntries, format == ArchiveFormat.TAR_GZIP, cancelled::get);
                    }
                }
                complete = true;
            } catch (Exception failure) {
                if (created != null) {
                    try {
                        partial = !DocumentsContract.deleteDocument(getContentResolver(), created);
                    } catch (Exception cleanupFailure) {
                        partial = true;
                    }
                }
            } finally {
                if (password != null) Arrays.fill(password, '\0');
            }
            String actualName = complete ? label(created) : null;
            int outcome = partial ? R.string.zip_create_partial
                    : cancelled.get() ? R.string.zip_create_cancelled : R.string.zip_create_error;
            runOnUiThread(() -> {
                writingZip = false;
                if (isFinishing() || isDestroyed()) return;
                progress.dismiss();
                String message = actualName == null ? getString(outcome) : getString(R.string.zip_created, actualName);
                new CaptureProtection.DialogBuilder(this).setMessage(message).setPositiveButton(R.string.ok, null).show();
                render();
            });
        });
    }

    private void selectVisible() {
        if (copying || visibleEntries.isEmpty()) return;
        selectingFiles = true;
        selection.clear();
        for (Entry entry : visibleEntries) {
            selection.put(entry.uri, entry);
        }
        selectionBar();
        refreshGrid.run();
    }

    private boolean allVisibleSelected() {
        return !selection.isEmpty() && visibleEntries.stream().allMatch(entry -> selection.containsKey(entry.uri));
    }

    private void toggleSelectAll() {
        if (copying) return;
        if (allVisibleSelected()) clearSelection();
        else selectVisible();
    }

    private void clearSelection() {
        selection.clear();
        selectionBar();
        refreshGrid.run();
    }

    private void exitSelection() {
        selectingFiles = false;
        clearSelection();
    }

    private void updateSelectAllButton() {
        if (selectAllButton == null) return;
        UiControls.updateSelectAll(selectAllButton, allVisibleSelected(), fg);
        centerSelectionIcon(selectAllButton);
        selectAllButton.setEnabled(!copying && (!visibleEntries.isEmpty() || !selection.isEmpty()));
    }

    private void selectionActions(Tab tab) {
        if (copying) return;
        LinkedHashMap<Integer, Runnable> actions = new LinkedHashMap<>();
        if (!selection.isEmpty() && selection.values().stream()
                .allMatch(entry -> supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_MOVE)
                        || supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_DELETE))) {
            actions.put(R.string.cut, this::cut);
        }
        if (!selection.isEmpty()) {
            actions.put(R.string.duplicate_item, () -> duplicate(tab, List.copyOf(selection.values())));
        }
        actions.put(R.string.exit_selection, this::exitSelection);
        actions.put(R.string.back, this::up);
        actions.put(R.string.create_menu, () -> createMenu(tab));
        actions.put(R.string.folder_actions, () -> folderMenu(tab));
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(getString(R.string.selection_actions, selection.size())), actions).show();
    }

    private static boolean supports(Entry entry, int flag) {
        return (entry.flags & flag) != 0;
    }

    private Entry renameableSelection() {
        if (selection.size() != 1) return null;
        Entry entry = selection.values().iterator().next();
        return supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_RENAME) ? entry : null;
    }

    private void renameSelection() {
        Entry entry = renameableSelection();
        if (!copying && entry != null) renameEntry(entry);
    }

    private void renameEntry(Entry entry) {
        if (copying) return;
        input(R.string.rename, entry.name, name -> {
            if (entry.name.equals(name)) return;
            copying = true;
            selectionBar();
            io.execute(() -> {
                Entry renamed = null;
                try {
                    Uri document = DocumentsContract.renameDocument(getContentResolver(), entry.uri, name);
                    if (document != null) {
                        Entry updated = new Entry();
                        updated.uri = DocumentsContract.buildDocumentUriUsingTree(entry.uri, DocumentsContract.getDocumentId(document));
                        updated.name = name;
                        updated.dir = entry.dir;
                        updated.mime = entry.dir ? entry.mime : FileTypes.mime(name, entry.mime);
                        updated.size = entry.size;
                        updated.date = entry.date;
                        updated.flags = entry.flags;
                        updated.folderSize = entry.folderSize;
                        renamed = updated;
                    }
                } catch (Exception ignored) {
                    // Report provider refusals on the UI thread.
                }
                Entry result = renamed;
                runOnUiThread(() -> {
                    copying = false;
                    if (isFinishing() || isDestroyed()) return;
                    if (result == null) {
                        selectionBar();
                        error();
                        return;
                    }
                    if (selection.remove(entry.uri) != null) selection.put(result.uri, result);
                    clipboard.replaceAll(queued -> queued.uri.equals(entry.uri) ? result : queued);
                    render();
                });
            });
        });
    }

    private void cut() {
        if (active < 0 || copying || selection.isEmpty()) return;
        moveSource = tabs.get(active).current();
        clipboard.clear();
        clipboard.addAll(selection.values());
        selection.clear();
        render();
    }

    private void confirmBatchDelete() {
        if (copying) return;
        ArrayList<Entry> batch = new ArrayList<>(selection.values());
        if (batch.isEmpty()) return;
        new CaptureProtection.DialogBuilder(this).setMessage(getString(R.string.delete_batch_confirm, batch.size()))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, (dialog, which) -> deleteBatch(batch)).show();
    }

    private void deleteBatch(List<Entry> batch) {
        copying = true;
        selectionBar();
        var stopped = new java.util.concurrent.atomic.AtomicBoolean();
        var progress = new ConversionProgress(this, R.string.delete, "", "", stopped);
        progress.update(new FileConverter.Progress(R.string.delete, 0, batch.size(), 0));
        io.execute(() -> {
            int attempted = 0;
            ArrayList<Entry> removed = new ArrayList<>();
            for (Entry entry : batch) {
                if (stopped.get() || Thread.currentThread().isInterrupted()) break;
                try {
                    if (supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_DELETE)
                            && DocumentsContract.deleteDocument(getContentResolver(), entry.uri)) removed.add(entry);
                } catch (Exception ignored) {
                    // Continue with the remaining entries.
                }
                int done = ++attempted;
                runOnUiThread(() -> { if (!stopped.get()) progress.update(new FileConverter.Progress(R.string.delete, done, batch.size(), 0)); });
            }
            runOnUiThread(() -> {
                copying = false;
                progress.dismiss();
                if (isFinishing() || isDestroyed()) return;
                for (Entry entry : removed) {
                    selection.remove(entry.uri);
                    clipboard.removeIf(queued -> queued.uri.equals(entry.uri));
                }
                if (clipboard.isEmpty()) moveSource = null;
                operationResult(R.string.delete_batch_result, removed.size(), batch.size() - removed.size());
            });
        });
    }

    private void paste() { paste(false); }

    private void paste(boolean keepBoth) {
        if (copying || active < 0 || clipboard.isEmpty()) return;
        if (tabs.get(active).container != null) return;
        Uri destination = tabs.get(active).current();
        Uri source = moveSource;
        if (source != null && source.equals(destination)) {
            new CaptureProtection.DialogBuilder(this).setMessage(R.string.move_destination)
                    .setPositiveButton(R.string.ok, null).show();
            return;
        }
        transfer(List.copyOf(clipboard), source, destination,
                source == null ? TransferMode.COPY : TransferMode.MOVE, keepBoth);
    }

    private enum TransferMode { COPY, MOVE, DUPLICATE }

    private void duplicate(Tab tab, List<Entry> entries) {
        if (copying || entries.isEmpty()) return;
        transfer(entries, null, tab.current(), TransferMode.DUPLICATE, false);
    }

    private void transfer(List<Entry> batch, Uri source, Uri destination, TransferMode mode, boolean keepBoth) {
        copying = true;
        selectionBar();
        TransferProgress progress = new TransferProgress(this, mode == TransferMode.MOVE, batch.size());
        progress.showQueue(batch.stream().map(entry -> entry.name).toList());
        transferProgress = progress;
        io.execute(() -> {
            var outcome = TransferBatch.run(batch, progress::cancelled, (index, entry) -> {
                progress.item(index, entry.name);
                DocumentTree.checkCancelled(progress::cancelled);
                switch (mode) {
                    case MOVE -> moveEntry(entry, source, destination, keepBoth, progress);
                    case COPY -> {
                        if (keepBoth) FileCopy.copyKeepingBoth(getContentResolver(), node(entry), destination,
                                progress::cancelled, progress::bytes);
                        else FileCopy.copy(getContentResolver(), node(entry), destination,
                                progress::cancelled, progress::bytes);
                    }
                    case DUPLICATE -> FileCopy.duplicate(getContentResolver(), node(entry), destination, progress::cancelled, progress::bytes);
                }
            });
            runOnUiThread(() -> {
                copying = false;
                if (mode != TransferMode.DUPLICATE) {
                    clipboard.clear();
                    clipboard.addAll(outcome.remaining());
                    if (clipboard.isEmpty()) moveSource = null;
                }
                if (isFinishing() || isDestroyed()) return;
                progress.dismiss();
                transferProgress = null;
                if (mode == TransferMode.DUPLICATE) {
                    operationResult(getString(R.string.duplicate_result, outcome.completed(), outcome.failed(), outcome.pending()));
                } else if (outcome.pending() != 0) {
                    int label = mode == TransferMode.COPY ? R.string.copy_stopped_result : R.string.move_stopped_result;
                    operationResult(getString(label, outcome.completed(), outcome.failed(), outcome.pending()));
                } else {
                    operationResult(mode == TransferMode.COPY ? R.string.copy_result : R.string.move_batch_result,
                            outcome.completed(), outcome.failed());
                }
            });
        });
    }

    private void moveEntry(Entry entry, Uri source, Uri destination, boolean keepBoth, TransferProgress progress)
            throws java.io.IOException {
        boolean sameProvider = Objects.equals(source.getAuthority(), destination.getAuthority());
        if (entry.dir && sameProvider && (DocumentsContract.getDocumentId(entry.uri).equals(DocumentsContract.getDocumentId(destination))
                || DocumentsContract.isChildDocument(getContentResolver(), entry.uri, destination))) {
            throw new java.io.IOException("Cannot move a folder into itself");
        }
        boolean nativeMove = !keepBoth && sameProvider && (RemoteDocumentsProvider.isRemote(source)
                ? RemoteDocumentsProvider.sameMount(source, destination)
                : LocalDocumentsProvider.AUTHORITY.equals(source.getAuthority())
                        ? LocalDocumentsProvider.sameVolume(source, destination)
                        : Objects.equals(DocumentsContract.getTreeDocumentId(source),
                                DocumentsContract.getTreeDocumentId(destination)))
                && supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_MOVE);
        if (!nativeMove) {
            if (!supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_DELETE)) {
                throw new java.io.IOException("Source cannot be removed");
            }
            FileCopy.moveAcross(getContentResolver(), node(entry), destination, keepBoth, progress::cancelled, progress::bytes);
            return;
        }
        if (DocumentsContract.moveDocument(getContentResolver(), entry.uri, source, destination) == null) {
            throw new java.io.IOException("Provider did not move the document");
        }
    }

    private void operationResult(int message, int done, int failed) {
        operationResult(getString(message, done, failed));
    }

    private void operationResult(String message) {
        new CaptureProtection.DialogBuilder(this).setMessage(message)
                .setPositiveButton(R.string.ok, null).show();
        render();
    }

    private void open(Entry entry) {
        if (associations.open(entry)) return;
        String mime = FileTypes.mime(entry.name, entry.mime);
        String extension = FileTypes.extension(entry.name);
        if (FileTypes.tar(entry.name, mime)) {
            openArchive(entry, "tar");
        } else if (FileTypes.rar(entry.name, mime)) {
            openArchive(entry, "rar");
        } else if (FileTypes.sevenZip(entry.name, mime)) {
            openArchive(entry, "7z");
        } else if (mime.equals("application/gzip") || mime.equals("application/x-gzip")
                || extension.equals("gz") || extension.equals("tgz")) {
            openGzip(entry, false);
        } else if (ConversionFormats.office(extension)) {
            startActivity(new Intent(this, OfficeViewerActivity.class).setData(entry.uri).putExtra("name", entry.name));
        } else if (mime.equals("application/zip") || FileTypes.zipFamily(entry.name)) {
            openArchive(entry, "zip");
        } else if (mime.equals("application/pdf") || extension.equals("pdf")) {
            startActivity(new Intent(this, PdfViewerActivity.class).setData(entry.uri).putExtra("name", entry.name));
        } else if (mime.startsWith("image/")) {
            openPhotoGallery(entry, mime);
        } else if (FileTypes.ambiguousCodeVideo(entry.name)) {
            openSourceOrVideo(entry, mime);
        } else if (CodeSyntax.forFile(entry.name) != CodeSyntax.Mode.NONE) {
            openTextEditor(entry);
        } else if (mime.startsWith("audio/") || mime.startsWith("video/")) {
            startActivity(new Intent(this, MediaViewerActivity.class).setDataAndType(entry.uri, mime)
                    .putExtra("name", entry.name));
        } else if (FileTypes.text(entry.name, mime)) {
            openTextEditor(entry);
        } else {
            openExternal(entry);
        }
    }

    private void openArchive(Entry entry, String format) {
        for (Tab tab : tabs) {
            if (tab.archive != null && entry.uri.equals(tab.archive.source)) {
                openArchiveTab(tab);
                return;
            }
        }
        var tab = new Tab(entry.uri, entry.name);
        tab.archive = new ArchiveTabState(tab.id, entry.uri, format);
        tabs.add(tab);
        drawTabs();
        openArchiveTab(tab);
    }

    private void openArchiveTab(Tab tab) {
        var ids = new ArrayList<String>();
        var titles = new ArrayList<String>();
        for (Tab candidate : tabs) {
            ids.add(candidate.id);
            titles.add(candidate.name());
        }
        startActivityForResult(new Intent(this, ZipBrowserActivity.class).setData(tab.archive.source)
                .putExtra("name", tab.name()).putExtra(tab.archive.format, true)
                .putExtra(ArchiveTabState.TAB, tab.id).putStringArrayListExtra(ArchiveTabState.IDS, ids)
                .putStringArrayListExtra(ArchiveTabState.TITLES, titles), OPEN_ARCHIVE_TAB);
    }

    private void receiveArchiveTab(int result, Intent data) {
        if (result != RESULT_OK || data == null) return;
        String target = data.getStringExtra(ArchiveTabState.TARGET);
        if (target == null) {
            section = 0;
            active = -1;
            draw();
            return;
        }
        for (int i = 0; i < tabs.size(); i++) {
            if (target.equals(tabs.get(i).id)) {
                selectTab(i);
                break;
            }
        }
    }

    private void openTextEditor(Entry entry) {
        startActivity(new Intent(this, TextEditorActivity.class).setData(entry.uri).putExtra("name", entry.name));
    }

    private void openSourceOrVideo(Entry entry, String mime) {
        io.execute(() -> {
            boolean text = false;
            try (var input = getContentResolver().openInputStream(entry.uri)) {
                if (input != null) text = TextEncoding.isTextSample(input.readNBytes(4096));
            } catch (java.io.IOException | RuntimeException ignored) {}
            boolean source = text;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (source) openTextEditor(entry);
                else startActivity(new Intent(this, MediaViewerActivity.class).setDataAndType(entry.uri, mime)
                        .putExtra("name", entry.name));
            });
        });
    }
    private void openPhotoGallery(Entry current, String mime) {
        var photos = new ArrayList<MediaViewerActivity.ImageFile>();
        List<Entry> galleryEntries = currentEntries.stream().anyMatch(entry -> current.uri.equals(entry.uri))
                ? currentEntries : List.of(current);
        for (Entry entry : galleryEntries) {
            if (!entry.dir && entry.mime != null && entry.mime.startsWith("image/")) {
                photos.add(new MediaViewerActivity.ImageFile(entry.uri, entry.name, entry.size, entry.date));
            }
        }
        try {
            MediaViewerActivity.openGallery(this,
                    new MediaViewerActivity.ImageFile(current.uri, current.name, current.size, current.date), photos, mime);
        } catch (RuntimeException unavailable) {
            error();
        }
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        root.requestApplyInsets();
        if (displayedContainer != null) displayedContainer.configurationChanged(configuration);
    }

    private void openGzip(Entry entry, boolean compress) {
        Intent intent = new Intent(this, GzipActivity.class).setData(entry.uri)
                .putExtra("name", entry.name).putExtra("compress", compress);
        startActivity(intent);
    }

    private void openExternal(Entry e){try{Intent in=FileAssociations.view(e.uri,FileTypes.mime(e.name,e.mime));startActivity(Intent.createChooser(in,e.name));}catch(Exception ex){error();}}
    private void receiveKeyfiles(int result, Intent data) {
        var receiver = keyfilesResult;
        keyfilesResult = null;
        if (receiver == null || result != RESULT_OK || data == null) return;
        LinkedHashSet<Uri> unique = new LinkedHashSet<>();
        if (data.getData() != null) unique.add(data.getData());
        ClipData clip = data.getClipData();
        if (clip != null) {
            if (clip.getItemCount() > ContainerKeyfiles.MAX_FILES) {
                Toast.makeText(this, R.string.container_keyfiles_limit, Toast.LENGTH_LONG).show();
                return;
            }
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) unique.add(uri);
            }
        }
        unique.removeIf(uri -> !"content".equals(uri.getScheme()));
        if (unique.isEmpty() || unique.size() > ContainerKeyfiles.MAX_FILES) {
            Toast.makeText(this, R.string.container_keyfiles_limit, Toast.LENGTH_LONG).show();
            return;
        }
        receiver.accept(List.copyOf(unique));
    }

    private void pickKeyfiles(java.util.function.Consumer<List<Uri>> receiver) {
        keyfilesResult = receiver;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(pick, PICK_KEYFILES);
        } catch (RuntimeException unavailable) {
            keyfilesResult = null;
            error();
        }
    }

    private void requestContainerPassword(Entry entry) {
        java.util.concurrent.Callable<ContainerHeader.Source> writable =
                LocalDocumentsProvider.AUTHORITY.equals(entry.uri.getAuthority())
                        && supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_WRITE) ? () -> {
                    var descriptor = getContentResolver().openFileDescriptor(entry.uri, "rw");
                    if (descriptor == null) throw new java.io.IOException("No writable source descriptor");
                    return new LocalWritableContainer(descriptor);
                } : null;
        requestContainerPassword(entry.name, entry.uri, null, () -> {
            ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(entry.uri, "r");
            if (descriptor == null) throw new java.io.IOException("No source descriptor");
            var stream = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
            return ContainerHeader.source(stream.getChannel(), stream);
        }, writable);
    }

    private void requestContainerPassword(String name, Uri source, ContainerBrowser parent,
            java.util.concurrent.Callable<ContainerHeader.Source> openSource,
            java.util.concurrent.Callable<ContainerHeader.Source> openWritableSource) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setSaveEnabled(false);
        input.setHint(R.string.container_password);
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), 0, dp(20), 0);
        fields.addView(input);
        EditText pimInput = new EditText(this);
        pimInput.setSingleLine(true);
        pimInput.setHint(R.string.container_pim);
        pimInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        pimInput.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(5)});
        pimInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        pimInput.setSaveEnabled(false);
        fields.addView(pimInput);
        ContainerKdf[] profiles = ContainerKdf.values();
        Spinner profileMenu = new Spinner(this);
        profileMenu.setContentDescription(getString(R.string.container_derivation));
        String[] profileNames = new String[profiles.length + 1];
        profileNames[0] = getString(R.string.container_detect_auto);
        for (int i = 0; i < profiles.length; i++) profileNames[i + 1] = profiles[i].label;
        profileMenu.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, profileNames));
        fields.addView(profileMenu);
        CheckBox backup = new CheckBox(this);
        backup.setText(R.string.container_backup);
        fields.addView(backup);
        CheckBox hiddenVolume = new CheckBox(this);
        hiddenVolume.setText(R.string.container_hidden);
        fields.addView(hiddenVolume);
        var readOnly = new CheckBox(this);
        readOnly.setText(R.string.property_read_only);
        readOnly.setChecked(true);
        if (openWritableSource != null) fields.addView(readOnly);
        ArrayList<Uri> keyfiles = new ArrayList<>();
        Button keyfilePicker = button(getString(R.string.container_choose_keyfiles), () -> {});
        Button clearKeyfiles = button(getString(R.string.container_clear_keyfiles), () -> {
            keyfiles.clear();
            keyfilePicker.setText(R.string.container_choose_keyfiles);
        });
        keyfilePicker.setOnClickListener(view -> pickKeyfiles(uris -> {
            keyfiles.clear();
            keyfiles.addAll(uris);
            keyfilePicker.setText(getString(R.string.container_keyfiles_count, uris.size()));
        }));
        fields.addView(keyfilePicker);
        fields.addView(clearKeyfiles);
        ScrollView fieldScroll = new ScrollView(this);
        fieldScroll.addView(fields);
        AlertDialog passwordDialog = new CaptureProtection.DialogBuilder(this).setTitle(name).setView(fieldScroll)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null).create();
        passwordDialog.setOnDismissListener(d -> {
            input.getText().clear();
            pimInput.getText().clear();
            keyfilesResult = null;
            keyfiles.clear();
        });
        passwordDialog.show();
        passwordDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int chosen = profileMenu.getSelectedItemPosition();
            ContainerKdf profile = chosen <= 0 ? null : profiles[chosen - 1];
            int pim = 0;
            try {
                if (pimInput.length() > 0) pim = Integer.parseInt(pimInput.getText().toString());
                (profile == null ? ContainerKdf.VERA_SHA512 : profile).iterations(pim);
            } catch (IllegalArgumentException invalid) {
                pimInput.setError(getString(profile == ContainerKdf.VERA_ARGON2ID
                        ? R.string.container_argon_pim_invalid : R.string.container_pim_invalid));
                return;
            }
            char[] password = new char[input.length()];
            input.getText().getChars(0, input.length(), password, 0);
            List<Uri> selectedKeys = List.copyOf(keyfiles);

            passwordDialog.dismiss();
            boolean writableMount = openWritableSource != null && !readOnly.isChecked();
            inspectContainer(name, source, parent, writableMount ? openWritableSource : openSource, profile, password, pim,
                    backup.isChecked(),
                    hiddenVolume.isChecked(), selectedKeys);
        });
    }

    private void inspectContainer(String name, Uri source, ContainerBrowser parent,
            java.util.concurrent.Callable<ContainerHeader.Source> openSource,
            ContainerKdf profile, char[] password, int pim, boolean backup, boolean hidden, List<Uri> keyfiles) {
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        AlertDialog progress = new CaptureProtection.DialogBuilder(this).setTitle(R.string.container_inspect)
                .setMessage(R.string.container_unlocking).setNegativeButton(R.string.cancel, null).create();
        progress.setOnCancelListener(dialog -> cancelled.set(true));
        progress.setOnDismissListener(dialog -> cancelled.set(true));
        progress.show();
        mounts.execute(() -> {
            ContainerHeader.Result result = null;
            ContainerHeader.Source input = null;
            byte[][] mixed = new byte[2][];
            boolean keyfileFailure = false;
            boolean lowMemory = false;
            try {
                if (!cancelled.get()) {
                    input = openSource.call();
                    if (input != null) {
                        ContainerKdf[] candidates = profile == null ? ContainerKdf.values() : new ContainerKdf[]{profile};
                        var sources = new ArrayList<ContainerKeyfiles.Source>();
                        for (Uri uri : keyfiles) sources.add(() -> getContentResolver().openInputStream(uri));
                        for (ContainerKdf candidate : candidates) {
                            if (cancelled.get() || Thread.currentThread().isInterrupted()) break;
                            if (profile == null && (candidate.trueCrypt && pim != 0
                                    || candidate == ContainerKdf.VERA_ARGON2ID && pim > 64)) continue;
                            int version = candidate.trueCrypt ? 1 : 0;
                            if (profile == null && candidate.trueCrypt && mixed[0] != null) {
                                if (mixed[0].length > 64) continue;
                                mixed[1] = mixed[0];
                            }
                            if (!sources.isEmpty() && mixed[version] == null) {
                                try { mixed[version] = ContainerKeyfiles.mix(password, candidate.trueCrypt, sources); }
                                catch (Exception failure) { keyfileFailure = true; break; }
                            }
                            try {
                                result = ContainerHeader.inspect(input, password, mixed[version],
                                        candidate, pim, null, backup, hidden);
                                break;
                            } catch (ContainerKdf.MemoryLimit shortage) {
                                lowMemory = true;
                            } catch (java.security.GeneralSecurityException mismatch) {
                                // Try the next derivation profile with the same supplied credentials.
                            }
                        }
                    }
                }
            } catch (Exception unavailable) {
                // The provider may have disconnected or may not support random access.
            } finally {
                Arrays.fill(password, (char) 0);
                for (byte[] bytes : mixed) if (bytes != null) Arrays.fill(bytes, (byte) 0);
                if (input != null && (result == null || result.session() == null)) {
                    try { input.close(); } catch (java.io.IOException ignored) {}
                }
            }
            ContainerHeader.Result inspected = result;
            boolean badKeyfile = keyfileFailure;
            boolean argonMemory = lowMemory;
            runOnUiThread(() -> {
                if (cancelled.get() || !progress.isShowing() || isFinishing() || isDestroyed()) {
                    if (inspected != null && inspected.session() != null) inspected.session().close();
                    return;
                }
                progress.setOnDismissListener(null);
                progress.dismiss();
                String message = inspected == null ? getString(argonMemory ? (profile == null ? R.string.container_auto_memory : R.string.container_argon_memory)
                        : badKeyfile ? R.string.container_keyfile_error : R.string.container_error)
                        : getString(R.string.container_result, Formatter.formatFileSize(this, inspected.bytes()),
                                inspected.filesystem() == null ? getString(R.string.unknown_format) : inspected.filesystem())
                                + "\n" + inspected.cipher().label;
                if (inspected != null && inspected.session() != null) {
                    if (parent != null && tabs.stream().noneMatch(tab -> tab.container != null
                            && tab.container.sharesMount(parent))) {
                        inspected.session().close();
                        return;
                    }
                    showContainerBrowser(inspected, source, name, message, parent);
                    return;
                }
                AlertDialog.Builder dialog = new CaptureProtection.DialogBuilder(this).setTitle(R.string.container_inspect)
                        .setMessage(message).setPositiveButton(R.string.ok, null);
                if (inspected != null && inspected.rootError()) {
                    dialog.setMessage(message + "\n" + getString(R.string.container_root_error));
                }
                showPrivateDialog(dialog);
            });
        });
    }

    private void showPrivateDialog(AlertDialog.Builder builder) {
        AlertDialog dialog = builder.create();
        dialog.show();
    }

    private void pickBatchDestination(java.util.function.Consumer<Uri> selected) {
        batchExportResult = selected;
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            startActivityForResult(picker, PICK_BATCH_EXPORT);
        } catch (RuntimeException unavailable) {
            batchExportResult = null;
            error();
        }
    }

    private void pickContainerFile(java.util.function.Consumer<List<Uri>> selected) {
        containerImportResult = selected;
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                    .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK_CONTAINER_FILE);
        } catch (RuntimeException unavailable) {
            containerImportResult = null;
            error();
        }
    }

    private void receiveContainerFile(int result, Intent data) {
        var receiver = containerImportResult;
        containerImportResult = null;
        if (receiver == null || result != RESULT_OK || data == null) return;
        var sources = new LinkedHashSet<Uri>();
        if (data.getData() != null) sources.add(data.getData());
        var clip = data.getClipData();
        if (clip != null) {
            if (clip.getItemCount() > DocumentTree.MAX_ENTRIES) { error(); return; }
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) sources.add(uri);
            }
        }
        sources.removeIf(uri -> !"content".equals(uri.getScheme()));
        if (!sources.isEmpty()) receiver.accept(List.copyOf(sources));
    }

    private void receiveBatchDestination(int result, Intent data) {
        var selected = batchExportResult;
        batchExportResult = null;
        if (selected == null || result != RESULT_OK || data == null) return;
        Uri tree = data.getData();
        if (tree != null && "content".equals(tree.getScheme()) && DocumentsContract.isTreeUri(tree)) {
            selected.accept(tree);
        } else error();
    }
    private void pickContainerDestination(String name, String mime, java.util.function.Consumer<Uri> receiver) {
        exportResult = receiver;
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime).putExtra(Intent.EXTRA_TITLE, name);
        try { startActivityForResult(pick, PICK_EXPORT); }
        catch (RuntimeException unavailable) { exportResult = null; error(); }
    }

    private void receiveExport(int result, Intent data) {
        var receiver = exportResult;
        exportResult = null;
        if (receiver != null && result == RESULT_OK && data != null && data.getData() != null) {
            receiver.accept(data.getData());
        }
    }

    private boolean isSafeExportDestination(Uri source, Uri output) {
        if (!"content".equals(output.getScheme()) || output.equals(source)) return false;
        if (!DocumentsContract.isDocumentUri(this, output)) return false;
        return !Objects.equals(source.getAuthority(), output.getAuthority())
                || !DocumentsContract.getDocumentId(source).equals(DocumentsContract.getDocumentId(output));
    }

    private void showContainerBrowser(ContainerHeader.Result volume, Uri source, String name, String summary,
            ContainerBrowser parent) {
        openContainerTab(new ContainerBrowser(this, io, sizeWorker, volume, name, summary,
                (destinationName, mime, receiver) -> pickContainerDestination(destinationName, mime, output -> {
                    if (!isSafeExportDestination(source, output)) error();
                    else receiver.accept(output);
                }), this::pickBatchDestination, this::pickContainerFile, output -> isSafeExportDestination(source, output),
                this::openContainerTab, this::confirmUnmount,
                (outer, nestedName, openSource) -> requestContainerPassword(nestedName, source, outer, openSource, null), parent));
    }

    private void openContainerTab(ContainerBrowser browser) {
        tabs.add(new Tab(browser));
        active = tabs.size() - 1;
        section = 0;
        draw();
    }

    private void checksum(Entry entry) {
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        var progress = new ConversionProgress(this, R.string.checksum, entry.name, "", cancelled);
        io.execute(() -> {
            String digest = null;
            try (java.io.InputStream input = getContentResolver().openInputStream(entry.uri)) {
                if (input == null || cancelled.get()) throw new java.io.IOException("Cannot read checksum source");
                java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
                byte[] buffer = new byte[65536];
                try {
                    while (!cancelled.get() && !Thread.currentThread().isInterrupted()) {
                        int count = input.read(buffer);
                        if (count == -1) {
                            StringBuilder hex = new StringBuilder(64);
                            for (byte b : sha.digest()) {
                                hex.append(Character.forDigit((b >>> 4) & 15, 16))
                                        .append(Character.forDigit(b & 15, 16));
                            }
                            digest = hex.toString();
                            break;
                        }
                        sha.update(buffer, 0, count);
                    }
                } finally {
                    Arrays.fill(buffer, (byte) 0);
                }
            } catch (Exception ignored) {
                // File may have been removed or its storage provider disconnected.
            } finally {
                String result = digest;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    progress.dismiss();
                    if (cancelled.get()) return;
                    TextView value = text(result == null ? getString(R.string.error) : result, 16, fg);
                    value.setTextIsSelectable(result != null);
                    new CaptureProtection.DialogBuilder(this).setTitle(R.string.checksum).setView(value)
                            .setPositiveButton(R.string.ok, null).show();
                });
            }
        });
    }

    private void checkRandomAccess(Entry e){
        Toast.makeText(this,R.string.checking_access,Toast.LENGTH_SHORT).show();
        io.execute(()->{boolean ok=false;try(android.os.ParcelFileDescriptor fd=getContentResolver().openFileDescriptor(e.uri,"r")){if(fd!=null)try(java.io.FileInputStream stream=new java.io.FileInputStream(fd.getFileDescriptor())){java.nio.channels.FileChannel channel=stream.getChannel();long size=channel.size();if(size>0){java.nio.ByteBuffer b=java.nio.ByteBuffer.allocate(1);int a=channel.read(b,0);b.clear();int z=channel.read(b,size-1);ok=a==1&&z==1;}}}catch(Exception ignored){}boolean available=ok;runOnUiThread(()->{if(!isFinishing()&&!isDestroyed())new CaptureProtection.DialogBuilder(this).setTitle(R.string.check_random_access).setMessage(available?R.string.random_access_yes:R.string.random_access_no).setPositiveButton(R.string.ok,null).show();});});
    }
    private void shareEntry(Entry entry) {
        if (!entry.dir) {
            openShareSheet(entry.uri, entry.name, FileTypes.mime(entry.name, entry.mime));
            return;
        }
        shareZip(List.of(entry), entry.name + ".zip");
    }

    private void shareSelection() {
        var items = List.copyOf(selection.values());
        if (items.isEmpty() || copying) return;
        if (items.size() == 1) { shareEntry(items.get(0)); return; }
        if (items.size() > 64 || items.stream().anyMatch(entry -> entry.dir)) {
            shareZip(items, getString(R.string.share_selection_name) + ".zip");
            return;
        }
        Entry first = items.get(0);
        String mime = FileTypes.mime(first.name, first.mime);
        String prefix = mime.substring(0, mime.indexOf('/') + 1);
        var uris = new ArrayList<Uri>(items.size());
        ClipData clips = ClipData.newRawUri(first.name, first.uri);
        for (int i = 0; i < items.size(); i++) {
            Entry entry = items.get(i);
            String type = FileTypes.mime(entry.name, entry.mime);
            if (!type.equals(mime) && !mime.equals("*/*")) mime = type.startsWith(prefix) && !prefix.isEmpty() ? prefix + "*" : "*/*";
            uris.add(entry.uri);
            if (i > 0) clips.addItem(new ClipData.Item(entry.uri));
        }
        Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE).setType(mime).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(clips);
        showShareSheet(send);
    }

    private void shareZip(List<Entry> entries, String name) {
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        AlertDialog progress = new CaptureProtection.DialogBuilder(this).setTitle(R.string.share_item)
                .setMessage(R.string.share_preparing).setNegativeButton(R.string.cancel, null).create();
        progress.setOnDismissListener(dialog -> cancelled.set(true));
        progress.show();
        io.execute(() -> {
            List<ZipWriter.Item> items = null;
            try {
                var files = archiveItems(entries.stream().map(this::node).toList(), cancelled::get);
                var planned = files.stream().map(file -> new ZipWriter.Item(
                        file.path(), file.node().modified(), file.source())).toList();
                ZipWriter.validate(planned, cancelled::get);
                items = planned;
            } catch (Exception unavailable) {
                // Show unavailable or unsupported folders in the foreground.
            }
            List<ZipWriter.Item> plan = items;
            runOnUiThread(() -> {
                if (cancelled.get() || isFinishing() || isDestroyed()) return;
                progress.dismiss();
                if (plan == null) {
                    new CaptureProtection.DialogBuilder(this).setMessage(R.string.share_zip_error)
                            .setPositiveButton(R.string.ok, null).show();
                    return;
                }
                openShareSheet(FolderShareProvider.prepare(this, name, plan), name, "application/zip");
            });
        });
    }

    private void openShareSheet(Uri uri, String name, String mime) {
        Intent send = new Intent(Intent.ACTION_SEND).setType(mime)
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri(name, uri));
        showShareSheet(send);
    }

    private void showShareSheet(Intent send) {
        try { startActivity(Intent.createChooser(send, getText(R.string.share_item))); }
        catch (RuntimeException unavailable) { error(); }
    }

    private void entryMenu(Tab tab, Entry entry) {
        var actions = new LinkedHashMap<Integer, Runnable>();
        boolean checked = selection.containsKey(entry.uri);
        actions.put(checked ? R.string.unselect_action : R.string.select_action, () -> {
            setSelected(entry, !checked);
            refreshGrid.run();
        });
        if (entry.dir) {
            actions.put(R.string.new_tab, () -> openRoot(entry.uri, entry.name));
            actions.put(R.string.add_favorite, () -> {
                Set<String> favorites = saved("favorites");
                favorites.add(entry.uri.toString());
                save("favorites", favorites);
                Toast.makeText(this, R.string.favorite_added, Toast.LENGTH_SHORT).show();
            });
        } else {
            if (CodeSyntax.forFile(entry.name) != CodeSyntax.Mode.NONE) {
                actions.put(R.string.editor_open_code, () -> openTextEditor(entry));
            }
            String mime = FileTypes.mime(entry.name, entry.mime);
            if (ConversionFormats.classify(FileTypes.extension(entry.name), mime) != ConversionFormats.Category.NONE
                    || FileTypes.text(entry.name, mime)) {
                actions.put(R.string.convert_action, () -> startActivity(new Intent(this, ConverterActivity.class)
                        .setData(entry.uri).putExtra("name", entry.name)));
            }
            actions.put(R.string.open_external, () -> openExternal(entry));
            actions.put(R.string.association_title, () -> associations.choose(entry));
            actions.put(R.string.gzip_compress, () -> openGzip(entry, true));
            actions.put(R.string.check_random_access, () -> checkRandomAccess(entry));
            actions.put(R.string.checksum, () -> checksum(entry));
            actions.put(R.string.container_action, () -> requestContainerPassword(entry));
        }
        actions.put(R.string.properties, () -> showEntryProperties(tab, entry));
        actions.put(R.string.share_item, () -> shareEntry(entry));
        if (!copying) actions.put(R.string.duplicate_item, () -> duplicate(tab, List.of(entry)));
        actions.put(R.string.rename, () -> renameEntry(entry));
        actions.put(R.string.delete, () -> new CaptureProtection.DialogBuilder(this).setMessage(R.string.delete_confirm)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.delete, (dialog, which) -> {
                    try {
                        if (!DocumentsContract.deleteDocument(getContentResolver(), entry.uri)) error();
                        else {
                            selection.remove(entry.uri);
                            clipboard.removeIf(queued -> queued.uri.equals(entry.uri));
                            if (clipboard.isEmpty()) moveSource = null;
                        }
                        render();
                    } catch (Exception failure) {
                        error();
                    }
                }).show());
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(entry.name), actions).show();
    }

    private void showEntryProperties(Tab tab, Entry entry) {
        var details = new ItemProperties(this, entry.name, entry.dir, entry.mime);
        details.add(R.string.property_location, String.join(" / ", tab.names));
        if (entry.dir) {
            propertyFolderUri = entry.uri;
            propertyFolderDetails = details.folder(entry.folderSize);
        } else {
            details.add(R.string.sort_size, ItemProperties.size(this, entry.size));
        }
        if (entry.date != 0) details.modified(entry.date);
        var permissions = new ArrayList<String>();
        if (supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_WRITE)) permissions.add(getString(R.string.property_write));
        if (supports(entry, DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE)) permissions.add(getString(R.string.create_menu));
        if (supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_RENAME)) permissions.add(getString(R.string.rename));
        if (supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_MOVE)) permissions.add(getString(R.string.property_move));
        if (supports(entry, DocumentsContract.Document.FLAG_SUPPORTS_DELETE)) permissions.add(getString(R.string.delete));
        details.add(R.string.property_actions, permissions.isEmpty()
                ? getString(R.string.property_no_actions) : String.join(" · ", permissions));
        AlertDialog dialog = details.dialog().setPositiveButton(R.string.ok, null).create();
        dialog.setOnDismissListener(unused -> {
            propertyFolderUri = null;
            propertyFolderDetails = null;
        });
        dialog.show();
    }
    interface Done{void accept(String s);}

    private void input(int title, String initial, Done done) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(initial);
        input.setSelectAllOnFocus(true);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        new CaptureProtection.DialogBuilder(this).setTitle(title).setView(input).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (!name.isEmpty()) done.accept(name);
                }).show();
    }
    private void input(String initial, Done done) { input(R.string.folder_name, initial, done); }
    private void createMenu(Tab t) {
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.create_menu),
                new int[]{R.string.create, R.string.create_file}, (dialog, choice) -> create(t, choice == 0)).show();
    }
    private void create(Tab t,boolean folder){input("",s->{try{if(DocumentsContract.createDocument(getContentResolver(),t.current(),folder?DocumentsContract.Document.MIME_TYPE_DIR:"application/octet-stream",s)==null)error();render();}catch(Exception ex){error();}});}
    private void folderMenu(Tab tab) {
        var actions = new LinkedHashMap<Integer, Runnable>();
        actions.put(R.string.refresh, this::render);
        actions.put(R.string.search_recursive, () -> chooseRecursiveSearch(tab));
        actions.put(R.string.add_favorite, () -> {
            Set<String> favorites = saved("favorites");
            favorites.add(tab.current().toString());
            save("favorites", favorites);
            Toast.makeText(this, R.string.favorite_added, Toast.LENGTH_SHORT).show();
        });
        actions.put(R.string.select_visible, this::selectVisible);
        if (!copying && !clipboard.isEmpty() && (moveSource == null || !moveSource.equals(tab.current()))) {
            actions.put(R.string.duplicate_item, () -> paste(true));
        }
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.folder_actions), actions).show();
    }

    private void chooseRecursiveSearch(Tab tab) {
        SearchDialogs.prompt(this, tab.name(), (query, options) -> searchTree(tab.current(), tab.name(), query, options));
    }
    private void searchTree(Uri rootUri, String rootName, String query, FolderSearch.Options options) {
        CancellationSignal cancel = new CancellationSignal();
        searchTask = cancel;
        var card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(8), dp(18), dp(6));
        var count = text(getString(R.string.search_progress, 0, 0), 14, muted);
        card.addView(count);
        var working = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        working.setIndeterminate(true);
        working.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(accent));
        card.addView(working);
        AlertDialog progress = new CaptureProtection.DialogBuilder(this).setTitle(R.string.search_recursive).setView(card)
                .setNegativeButton(R.string.cancel, null).create();
        progress.setOnDismissListener(dialog -> {
            cancel.cancel();
            if (searchTask == cancel) searchTask = null;
        });
        progress.show();
        searches.execute(() -> {
            FolderSearch.Result<Entry> found;
            try {
                var root = new FolderSearch.Entry<Entry>(DocumentsContract.getDocumentId(rootUri), rootName, true, null);
                String needle = query.toLowerCase(java.util.Locale.ROOT);
                var text = new FileContentSearch(this, query, cancel::throwIfCanceled);
                long[] next = {0};
                found = FolderSearch.find(root, query, options,
                        (folder, remaining) -> searchChildren(rootUri, folder.id(), remaining, cancel, needle, options),
                        cancel::throwIfCanceled, step -> {
                            long now = android.os.SystemClock.elapsedRealtime();
                            if (now < next[0]) return;
                            next[0] = now + 160;
                            runOnUiThread(() -> {
                                if (progress.isShowing()) count.setText(getString(R.string.search_progress, step.scanned(), step.matches()));
                            });
                        }, child -> {
                            Entry entry = child.value();
                            if (entry == null) return null;
                            if (entry.size < 0 && RemoteDocumentsProvider.isRemote(entry.uri)) {
                                throw new java.io.IOException("Network file size unavailable");
                            }
                            return text.find(entry.name, entry.mime, entry.size,
                                    () -> getContentResolver().openInputStream(entry.uri));
                        });
                if (text.limited()) found = new FolderSearch.Result<>(found.matches(), true, found.inaccessible());
            } catch (OperationCanceledException stopped) {
                return;
            } catch (RuntimeException unavailable) {
                found = new FolderSearch.Result<>(List.of(), false, 1);
            }
            FolderSearch.Result<Entry> result = found;
            runOnUiThread(() -> {
                if (cancel.isCanceled() || isDestroyed() || !progress.isShowing()) return;
                progress.dismiss();
                showSearchResults(rootUri, result);
            });
        });
    }

    private FolderSearch.Batch<Entry> searchChildren(Uri rootUri, String id, int remaining, CancellationSignal cancel,
            String needle, FolderSearch.Options options)
            throws java.io.IOException {
        Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(rootUri, id);
        var fields = new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_FLAGS};
        var found = new ArrayList<FolderSearch.Entry<Entry>>();
        boolean legacyHidden = prefs.getBoolean("hidden", true);
        boolean hiddenFiles = prefs.getBoolean("hidden_files", legacyHidden);
        boolean hiddenFolders = prefs.getBoolean("hidden_folders", legacyHidden);
        int scanned = 0;
        try (Cursor rows = getContentResolver().query(uri, fields, null, null, null, cancel)) {
            if (rows == null) throw new java.io.IOException("Folder unavailable");
            while (rows.moveToNext()) {
                cancel.throwIfCanceled();
                if (scanned == remaining) return new FolderSearch.Batch<>(found, scanned, true);
                scanned++;
                String childId = rows.getString(0), name = rows.getString(1), mime = rows.getString(2);
                if (childId == null || name == null) continue;
                boolean folder = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                if (name.startsWith(".") && !(folder ? hiddenFolders : hiddenFiles)) continue;
                String normalized = name.toLowerCase(java.util.Locale.ROOT);
                boolean type = options.kind() == FolderSearch.Kind.ALL || folder == (options.kind() == FolderSearch.Kind.FOLDERS);
                boolean nameMatches = options.exact() ? normalized.equals(needle) : normalized.contains(needle);
                boolean canRead = options.contents() && !folder && FileContentSearch.supports(name, mime);
                if (!type || (!nameMatches && !canRead)) {
                    if (folder && options.recursive()) found.add(new FolderSearch.Entry<>(childId, name, true, null));
                    continue;
                }
                Entry entry = new Entry();
                entry.uri = DocumentsContract.buildDocumentUriUsingTree(rootUri, childId);
                entry.name = name;
                entry.mime = folder ? mime : FileTypes.mime(name, mime);
                entry.dir = folder;
                entry.size = rows.isNull(3) ? -1 : rows.getLong(3);
                entry.date = rows.isNull(4) ? 0 : rows.getLong(4);
                entry.flags = rows.getInt(5);
                found.add(new FolderSearch.Entry<>(childId, name, folder, entry));
            }
        } catch (RuntimeException unavailable) {
            cancel.throwIfCanceled();
            throw new java.io.IOException("Folder unavailable", unavailable);
        }
        return new FolderSearch.Batch<>(found, scanned, false);
    }

    private void showSearchResults(Uri rootUri, FolderSearch.Result<Entry> result) {
        SearchDialogs.showResults(this, result, match -> openSearchResult(rootUri, match));
    }

    private void openSearchResult(Uri rootUri, FolderSearch.Match<Entry> match) {
        Entry found = match.entry().value();
        if (found.dir) {
            openRoot(found.uri, found.name);
            return;
        }
        int[] labels = {R.string.container_open_file, R.string.search_open_parent};
        showPrivateDialog(UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(found.name), labels, (d, which) -> {
            if (which == 1) {
                openRoot(DocumentsContract.buildDocumentUriUsingTree(rootUri, match.parent().id()), match.parent().name());
                return;
            }
            if (match.content() != null && match.content().page() >= 0) {
                startActivity(new Intent(this, PdfViewerActivity.class).setData(found.uri)
                        .putExtra("name", found.name).putExtra("page", match.content().page()));
            } else open(found);
        }).setNegativeButton(R.string.cancel, null));
    }
    private void check(LinearLayout rows, int label, String key, boolean fallback) {
        Switch toggle = new Switch(this);
        toggle.setText(label);
        toggle.setTextColor(fg);
        toggle.setTextSize(14 * fontScale);
        if (boldText) toggle.setTypeface(null, android.graphics.Typeface.BOLD);
        toggle.setPaddingRelative(dp(12), dp(8), dp(12), dp(8));
        toggle.setMinimumHeight(dp(52));
        toggle.setSwitchPadding(dp(16));
        toggle.setBackground(UiControls.background(this, Color.TRANSPARENT, accent));
        toggle.setThumbTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}}, new int[]{accent, muted}));
        toggle.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}}, new int[]{
                        Appearance.blend(palette.panel(), accent, 54), Appearance.blend(palette.panel(), muted, 46)}));
        toggle.setChecked(prefs.getBoolean(key, fallback));
        toggle.setOnCheckedChangeListener((button, enabled) -> {
            prefs.edit().putBoolean(key, enabled).apply();
            if (CaptureProtection.SETTING.equals(key)) CaptureProtection.apply(getWindow());
            if (key.equals("font_bold") || key.equals("theme_effects")) draw();
        });
        addSettingsRow(rows, toggle);
    }

    private void appearanceSettings(LinearLayout rows) {
        int family = Appearance.family(prefs), color = Appearance.accentChoice(prefs);
        addSettingChoice(rows, R.string.theme_family, getString(Appearance.themeName(family)), () -> chooseAppearance(true));
        addSettingChoice(rows, R.string.theme_accent, getString(color < 0
                ? R.string.theme_accent_recommended : Appearance.ACCENTS[color]), () -> chooseAppearance(false));
        int[] scales = {90, 100, 115, 130};
        int current = prefs.getInt("font_percent", 100);
        String[] labels = Arrays.stream(scales).mapToObj(value -> value + "%").toArray(String[]::new);
        addSettingChoice(rows, R.string.font_scale, current + "%", () ->
                new CaptureProtection.DialogBuilder(this).setTitle(R.string.font_scale)
                        .setSingleChoiceItems(labels, Arrays.binarySearch(scales, current), (dialog, position) -> {
                            prefs.edit().putInt("font_percent", scales[position]).apply();
                            dialog.dismiss();
                            draw();
                        }).show());
        check(rows, R.string.font_bold, "font_bold", false);
        check(rows, R.string.theme_effects, "theme_effects", true);
    }

    private void chooseAppearance(boolean chooseFamily) {
        int family = Appearance.family(prefs), accentChoice = Appearance.accentChoice(prefs);
        var labels = new ArrayList<String>();
        if (chooseFamily) {
            for (int index = 0; index < Appearance.themeCount(); index++) {
                labels.add(getString(Appearance.themeName(index)));
            }
        } else {
            labels.add(getString(R.string.theme_accent_recommended));
            for (int label : Appearance.ACCENTS) labels.add(getString(label));
        }
        var choices = new ArrayAdapter<String>(this, android.R.layout.select_dialog_singlechoice, labels) {
            @Override public View getView(int position, View reusable, ViewGroup parent) {
                CheckedTextView row = (CheckedTextView) super.getView(position, reusable, parent);
                Appearance.Palette sample = Appearance.palette(chooseFamily ? position : family,
                        chooseFamily ? Appearance.accentChoice(prefs, position) : position - 1);
                var swatch = new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{sample.background(), sample.panel(), sample.tile(), sample.accent()});
                swatch.setCornerRadius(dp(4));
                swatch.setStroke(dp(1), sample.muted());
                swatch.setBounds(0, 0, dp(52), dp(24));
                row.setCompoundDrawablePadding(dp(12));
                row.setCompoundDrawablesRelative(swatch, null, null, null);
                row.setMinimumHeight(dp(48));
                return row;
            }
        };
        new CaptureProtection.DialogBuilder(this).setTitle(chooseFamily ? R.string.theme_family : R.string.theme_accent)
                .setSingleChoiceItems(choices, chooseFamily ? family : accentChoice + 1, (dialog, position) -> {
                    var edit = prefs.edit();
                    if (chooseFamily) {
                        if (Appearance.hasPreset(position) && !Appearance.hasPreset(family) && !prefs.contains("accent")) {
                            edit.putInt("accent", accentChoice);
                        }
                        edit.putInt("palette_family", position);
                    } else {
                        edit.putInt(Appearance.accentKey(family), position - 1);
                    }
                    edit.apply();
                    dialog.dismiss();
                    draw();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void settings() {
        settingsScroll = scroll();
        LinearLayout layout = column(settingsScroll);
        layout.setPaddingRelative(dp(12), dp(4), dp(12), dp(18));
        layout.setClipToPadding(false);
        TextView title = text(getString(R.string.settings), 22, fg);
        title.setAccessibilityHeading(true);
        title.setPaddingRelative(dp(4), dp(6), dp(4), dp(2));
        layout.addView(title);
        appearanceSettings(settingsGroup(layout, R.string.settings_appearance));

        LinearLayout catalog = settingsGroup(layout, R.string.settings_catalog);
        int[] modes = {R.string.view_auto, R.string.view_list, R.string.view_grid};
        int mode = Math.max(0, Math.min(modes.length - 1, prefs.getInt("display_mode", 0)));
        addSettingChoice(catalog, R.string.view_mode, getString(modes[mode]), this::chooseDisplayMode);
        addSettingChoice(catalog, R.string.settings_grid_columns,
                gridColumnsLabel(prefs.getInt(AdaptiveFileGrid.COLUMN_SETTING, 0)), this::chooseGridColumns);
        int order = switch (prefs.getString("sort", "name")) {
            case "size" -> R.string.sort_size;
            case "date" -> R.string.sort_date;
            case "type" -> R.string.sort_type;
            default -> R.string.sort_name;
        };
        addSettingChoice(catalog, R.string.sort, getString(order) + " · "
                + getString(prefs.getBoolean("desc", false) ? R.string.descending : R.string.ascending), this::chooseFolderSort);
        check(catalog, R.string.hidden_files, "hidden_files", prefs.getBoolean("hidden", true));
        check(catalog, R.string.hidden_folders, "hidden_folders", prefs.getBoolean("hidden", true));
        check(catalog, R.string.extensions, "extensions", true);
        check(catalog, R.string.settings_scroll, "remember_scroll", true);

        LinearLayout fileApps = settingsGroup(layout, R.string.association_settings);
        addSettingChoice(fileApps, R.string.association_extensions, null, associations::settings);

        LinearLayout media = settingsGroup(layout, R.string.settings_media);
        check(media, R.string.settings_audio_autoplay, "audio_autoplay", true);
        check(media, R.string.settings_autoplay, "video_autoplay", true);
        check(media, R.string.settings_video_repeat, "video_repeat", true);
        check(media, R.string.settings_rotate_fullscreen, "video_rotate_fullscreen", true);
        check(media, R.string.settings_hide_video_controls, "video_hide_controls", true);
        check(media, R.string.settings_hide_photo_controls, "photo_hide_controls", true);
        addSettingChoice(media, R.string.settings_default_speed,
                PlaybackScreen.speedText(prefs.getFloat("playback_default_speed", 1f)), this::chooseDefaultSpeed);

        LinearLayout terminal = settingsGroup(layout, R.string.ssh_terminal);
        addSettingChoice(terminal, R.string.ssh_background, TerminalAppearance.hex(TerminalAppearance.color(this, true)),
                () -> TerminalAppearance.chooseColor(this, true, this::render));
        addSettingChoice(terminal, R.string.ssh_foreground, TerminalAppearance.hex(TerminalAppearance.color(this, false)),
                () -> TerminalAppearance.chooseColor(this, false, this::render));
        addSettingChoice(terminal, R.string.ssh_font, getString(TerminalAppearance.FONT_LABELS[TerminalAppearance.font(this)]),
                () -> TerminalAppearance.chooseFont(this, this::render));
        addSettingChoice(terminal, R.string.ssh_font_size, getString(R.string.ssh_font_sp, TerminalAppearance.size(this)),
                () -> TerminalAppearance.chooseSize(this, this::render));

        LinearLayout languageRows = settingsGroup(layout, R.string.settings_language);
        var supportedLocales = new LocaleConfig(this).getSupportedLocales();
        var codes = new ArrayList<String>();
        var names = new ArrayList<String>();
        codes.add("");
        names.add(getString(R.string.system));
        for (int i = 0; supportedLocales != null && i < supportedLocales.size(); i++) {
            Locale locale = supportedLocales.get(i);
            String tag = locale.toLanguageTag();
            codes.add(tag);
            names.add(switch (tag) {
                case "zh" -> "简体中文";
                case "zh-Hant" -> "繁體中文";
                case "tt" -> "Татарча";
                case "myv" -> "Эрзянь кель";
                case "mdf" -> "Мокшень кяль";
                default -> {
                    String name = locale.getDisplayName(locale);
                    int first = name.offsetByCodePoints(0, 1);
                    yield name.substring(0, first).toUpperCase(locale) + name.substring(first);
                }
            });
        }
        String[] languages = names.toArray(String[]::new);
        var manager = getSystemService(android.app.LocaleManager.class);
        var locales = manager.getApplicationLocales();
        int language = 0;
        if (!locales.isEmpty()) {
            var locale = locales.get(0);
            language = codes.indexOf(locale.toLanguageTag());
            if (language < 0 && "zh".equals(locale.getLanguage()) && "Hant".equals(
                    android.icu.util.ULocale.addLikelySubtags(android.icu.util.ULocale.forLocale(locale)).getScript())) {
                language = codes.indexOf("zh-Hant");
            }
            if (language < 0) language = Math.max(0, codes.indexOf(locale.getLanguage()));
        }
        int selectedLanguage = language;
        addSettingChoice(languageRows, R.string.language, languages[selectedLanguage], () ->
                new CaptureProtection.DialogBuilder(this).setTitle(R.string.language).setSingleChoiceItems(languages, selectedLanguage, (dialog, which) -> {
                    dialog.dismiss();
                    manager.setApplicationLocales(android.os.LocaleList.forLanguageTags(codes.get(which)));
                }).setNegativeButton(R.string.cancel, null).show());

        LinearLayout about = settingsGroup(layout, R.string.settings_application);
        check(about, R.string.settings_block_screenshots, CaptureProtection.SETTING, true);
        addSettingChoice(about, R.string.privacy_audit, null, () -> showPrivacyAudit(false));
        addSettingChoice(about, R.string.privacy_system, null, () -> showPrivacyAudit(true));
        addSettingChoice(about, R.string.about_app, appVersion(), this::aboutApp);
        ScrollView page = settingsScroll;
        page.post(() -> { if (settingsScroll == page) page.scrollTo(0, settingsPosition); });
    }

    private void showPrivacyAudit(boolean systemFirst) {
        PrivacyAudit.show(this, sizeWorker, systemFirst,
                () -> new PrivacyAudit.Memory(clipboard.size(), currentEntries.size(), tabs.size(), thumbnails.memoryBytes(),
                        RemoteDocumentsProvider.mountedCount(), (int) tabs.stream().filter(tab -> tab.container != null).count()),
                () -> { clipboard.clear(); moveSource = null; }, thumbnails::clear);
    }

    private LinearLayout settingsGroup(LinearLayout layout, int title) {
        TextView heading = text(getString(title), 13, accent);
        heading.setAccessibilityHeading(true);
        heading.setPaddingRelative(dp(4), dp(16), dp(4), dp(5));
        layout.addView(heading);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        styleCard(rows);
        layout.addView(rows, new LinearLayout.LayoutParams(-1, -2));
        return rows;
    }

    private void styleCard(View card) {
        boolean effects = Appearance.effects(this);
        card.setBackground(Appearance.card(this, palette, effects));
        card.setClipToOutline(true);
        Appearance.cardShadow(card, palette, effects);
    }

    private void addSettingsRow(LinearLayout rows, View row) {
        if (rows.getChildCount() != 0) {
            View divider = new View(this);
            divider.setBackgroundColor(Appearance.blend(palette.panel(), muted, 25));
            divider.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, dp(1));
            line.setMarginStart(dp(12));
            line.setMarginEnd(dp(12));
            rows.addView(divider, line);
        }
        rows.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private void addSettingChoice(LinearLayout rows, int label, String value, Runnable action) {
        String name = getString(label);
        CharSequence content = name;
        if (value != null) {
            var styled = new android.text.SpannableString(name + "\n" + value);
            int start = name.length() + 1;
            styled.setSpan(new android.text.style.RelativeSizeSpan(.86f), start, styled.length(), 0);
            styled.setSpan(new android.text.style.ForegroundColorSpan(muted), start, styled.length(), 0);
            content = styled;
        }
        Button item = UiControls.text(this, content, fg, Color.TRANSPARENT, accent, action);
        item.setTextSize(14 * fontScale);
        item.setTypeface(null, boldText ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        item.setPaddingRelative(dp(12), dp(8), dp(12), dp(8));
        item.setMinimumHeight(dp(52));
        item.setMinHeight(dp(52));
        item.setSingleLine(false);
        item.setCompoundDrawablePadding(dp(12));
        item.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_ui_next, 0);
        item.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(muted));
        addSettingsRow(rows, item);
    }

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) {
            return getString(R.string.unknown_format);
        }
    }

    private void aboutApp() {
        var palette = Appearance.palette(this);
        var scroll = new android.widget.ScrollView(this);
        var content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int inset = UiControls.dp(this, 20);
        content.setPadding(inset, inset, inset, inset);
        scroll.addView(content);
        var badge = new android.widget.ImageView(this);
        badge.setImageResource(R.mipmap.ic_launcher);
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        content.addView(badge, new LinearLayout.LayoutParams(UiControls.dp(this, 52), UiControls.dp(this, 52)));
        long build = 0;
        try { build = getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode(); }
        catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
        var summary = new TextView(this);
        summary.setText(R.string.about_summary);
        summary.setTextSize(15);
        summary.setTextColor(palette.foreground());
        summary.setPadding(0, inset, 0, inset);
        content.addView(summary);
        var version = new TextView(this);
        version.setText(getString(R.string.about_build_info, appVersion(), build, getPackageName()));
        version.setTextColor(palette.foreground());
        version.setTextIsSelectable(true);
        version.setPadding(inset, inset, inset, inset);
        version.setBackground(UiControls.background(this, palette.panel(), palette.accent()));
        content.addView(version);
        var components = new TextView(this);
        components.setText(R.string.about_components);
        components.setTextColor(palette.muted());
        components.setPadding(0, inset, 0, inset / 2);
        content.addView(components);
        var dialog = new CaptureProtection.DialogBuilder(this).setTitle(R.string.app_name).setView(scroll)
                .setPositiveButton(R.string.close, null).create();
        for (int label : new int[]{R.string.about_licenses, R.string.about_source_notices}) {
            var action = UiControls.text(this, getString(label), palette.foreground(), palette.tile(), palette.accent(), () -> {
                dialog.dismiss();
                if (label == R.string.about_licenses) showLicenses();
                else showLicense(getString(label), "sources");
            });
            var params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = inset / 3;
            content.addView(action, params);
        }
        var github = UiControls.text(this, getString(R.string.about_github_profile),
                palette.foreground(), palette.tile(), palette.accent(), () -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://github.com/AkhmetshinRustem?tab=repositories")));
                    } catch (android.content.ActivityNotFoundException unavailable) {
                        error();
                    }
                });
        var githubParams = new LinearLayout.LayoutParams(-1, -2);
        githubParams.topMargin = inset / 3;
        content.addView(github, githubParams);
        var copyright = new TextView(this);
        copyright.setText(R.string.about_copyright);
        copyright.setTextColor(palette.muted());
        copyright.setPadding(0, inset / 2, 0, 0);
        content.addView(copyright);
        dialog.show();
    }

    private void showLicenses() {
        String[] names = {"GNU GPL v3", "Bouncy Castle", "libarchive-android", "libarchive",
                "bzip2", "liblzma", "BSD Zero Clause", "LZ4", "Zstandard", "Mbed TLS", "zlib",
                "Apache Commons Compress", "Apache Commons IO", "Apache Commons Codec", "Apache Commons Lang", "XZ for Java",
                "SMBJ, asn-one, MBassador, SLF4J", "JSch", "Tesseract / Leptonica / libpng / libjpeg", "FFmpegKit / FFmpeg", "Apache POI / Commons / Log4j / SparseBitSet", "PDFBox / FontBox", "Liberation Sans", "Termux / Android Terminal Emulator"};
        String[] files = {"gpl-3.0", "bouncycastle", "libarchive-android", "libarchive",
                "bzip2", "xz", "xz-0bsd", "lz4", "zstd", "mbedtls", "zlib",
                "commons-compress-1.28.0", "commons-io-2.21.0", "commons-codec-1.20.0", "commons-lang3-3.18.0", "xz-1.12",
                "smb-components", "jsch", "ocr", "ffmpeg", "office", "pdfbox", "liberation-ofl", "terminal"};
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(R.string.about_licenses), names,
                (dialog, which) -> { if (files[which].equals("ffmpeg")) showFfmpegLicenses("ffmpeg-native"); else showLicense(names[which], files[which]); })
                .setNegativeButton(R.string.close, null).show();
    }

    private void showFfmpegLicenses(String directory) {
        try {
            String[] entries = getAssets().list("licenses/" + directory);
            if (entries == null || entries.length == 0) return;
            java.util.Arrays.sort(entries, java.util.Comparator.<String>comparingInt(item -> item.equals("NOTICE.txt") ? 0 : 1)
                    .thenComparing(java.util.Comparator.naturalOrder()));
            UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle("FFmpegKit / FFmpeg"), entries, (dialog, index) -> {
                String name = entries[index];
                String path = directory + "/" + name;
                try {
                    String[] children = getAssets().list("licenses/" + path);
                    if (children != null && children.length > 0) showFfmpegLicenses(path);
                    else showLicense(name, path, false);
                } catch (java.io.IOException unavailable) { error(); }
            }).setNegativeButton(R.string.close, null).show();
        } catch (java.io.IOException unavailable) { error(); }
    }

    private void showLicense(String title, String file) { showLicense(title, file, true); }

    private void showLicense(String title, String file, boolean extension) {
        try (var input = getAssets().open("licenses/" + file + (extension ? ".txt" : ""))) {
            String license = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            var palette = Appearance.palette(this);
            var scroll = new android.widget.ScrollView(this);
            var text = new TextView(this);
            int inset = UiControls.dp(this, 20);
            text.setPadding(inset, inset, inset, inset);
            text.setTextColor(palette.foreground());
            text.setTextIsSelectable(true);
            text.setText(license);
            scroll.addView(text);
            new CaptureProtection.DialogBuilder(this).setTitle(title).setView(scroll)
                    .setPositiveButton(R.string.close, null).show();
        } catch (java.io.IOException unavailable) {
            error();
        }
    }

    private void chooseDefaultSpeed() {
        float[] speeds = PlaybackScreen.speedChoices();
        float current = prefs.getFloat("playback_default_speed", 1f);
        String[] choices = new String[speeds.length];
        int checked = -1;
        for (int i = 0; i < speeds.length; i++) {
            choices[i] = PlaybackScreen.speedText(speeds[i]);
            if (speeds[i] == current) checked = i;
        }
        new CaptureProtection.DialogBuilder(this).setTitle(R.string.settings_default_speed).setSingleChoiceItems(choices, checked, (dialog, which) -> {
            prefs.edit().putFloat("playback_default_speed", speeds[which]).apply();
            dialog.dismiss();
            render();
        }).setNegativeButton(R.string.cancel, null).show();
    }

    private void chooseGridColumns() {
        int[] values = {0, 1, 2, 3, 4, 5, 6};
        int current = prefs.getInt(AdaptiveFileGrid.COLUMN_SETTING, 0);
        String[] labels = Arrays.stream(values).mapToObj(this::gridColumnsLabel).toArray(String[]::new);
        new CaptureProtection.DialogBuilder(this).setTitle(R.string.settings_grid_columns)
                .setSingleChoiceItems(labels, Arrays.binarySearch(values, current), (dialog, which) -> {
                    prefs.edit().putInt(AdaptiveFileGrid.COLUMN_SETTING, values[which]).apply();
                    dialog.dismiss();
                    render();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private String gridColumnsLabel(int columns) {
        return FileViewOptions.columnsLabel(this, columns);
    }
    private void up(){if(active>=0){Tab t=tabs.get(active);if(t.container!=null && t.container.goUp())return;if(t.path.size()>1){t.path.remove(t.path.size()-1);t.names.remove(t.names.size()-1);draw();}else{active=-1;draw();}}}
    @Override public void onBackPressed(){if(section!=0){section=0;draw();}else if(active>=0){if(tabs.get(active).container==null&&selectingFiles)exitSelection();else up();}else super.onBackPressed();}
    private void error(){Toast.makeText(this,R.string.error,Toast.LENGTH_LONG).show();}
    @Override protected void onStop() {
        thumbnails.clear();
        if (displayedContainer != null) displayedContainer.pauseMedia();
        super.onStop();
    }

    @Override protected void onDestroy(){StorageAnalysisActivity.remove(analysisSession);generation++;if(transferProgress!=null)transferProgress.stop();if(storageManager!=null)storageManager.unregisterStorageVolumeCallback(storageCallback);thumbnails.close();ui.removeCallbacksAndMessages(null);cancelSizeScan();sizeWorker.shutdownNow();if(searchTask!=null)searchTask.cancel();searches.shutdownNow();closeNetworkTerminal();for(Tab tab:tabs){if(tab.archive!=null&&!isChangingConfigurations())ArchiveTabState.remove(tab.id);if(tab.container!=null)tab.container.close();else if(!isChangingConfigurations()&&RemoteDocumentsProvider.isRemote(tab.root))RemoteDocumentsProvider.release(tab.root);}mounts.shutdown();io.shutdownNow();super.onDestroy();}
}



































