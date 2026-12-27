package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class FtpsActivity extends Activity {
    private static final int SAVE = 51;
    private static final int UPLOAD = 52;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayDeque<String> path = new ArrayDeque<>();
    private final ArrayList<FtpsClient.Entry> visible = new ArrayList<>();
    private final FolderScroll<String, String> scrollPositions = new FolderScroll<>();
    private BrowserFiles<FtpsClient.Entry> files;
    private BrowserTabs tabs;
    private Button selectAll, selectionActions;
    private ThumbnailLoader thumbnails;
    private volatile int directoryGeneration;
    private List<FtpsClient.Entry> listing = List.of();
    private FtpsClient client;
    private FtpsClient.Entry pendingDownload;
    private TransferProgress transfer;
    private Appearance.Palette palette;
    private LinearLayout root;
    private TextView status, address;
    private Button up, actions;
    private Button search;
    private String host = "", initialPort = "21", user = "";
    private boolean busy, connected;
    private FtpsClient.Mode mode = FtpsClient.Mode.EXPLICIT_TLS;
    private int sort;
    private int filter;
    private Button filterButton;
    private boolean reverse;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        palette = Appearance.palette(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Appearance.backdrop(root, palette, Appearance.effects(this));
        setContentView(root);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        root.requestApplyInsets();
        showLogin(0);
    }

    private void showLogin(int message) {
        connected = false;
        root.removeAllViews();
        ScrollView scroll = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(12), dp(16), dp(12));
        scroll.addView(form);
        root.addView(scroll);
        form.addView(text(getString(R.string.ftps_title), 22));
        form.addView(text(getString(R.string.ftps_connection_note), 14));
        EditText server = field(R.string.ftps_server, host, android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        EditText port = field(R.string.ftps_port, initialPort, android.text.InputType.TYPE_CLASS_NUMBER);
        EditText username = field(R.string.ftps_user, user, android.text.InputType.TYPE_CLASS_TEXT);
        EditText password = field(R.string.ftps_password, "", android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(server);
        form.addView(port);
        int[] protocols = {R.string.ftp_explicit, R.string.ftps_implicit, R.string.ftp_plain};
        int[] selectedMode = {mode.ordinal()};
        Button transport = ConnectionForm.button(this, palette, protocols[selectedMode[0]], false, () -> {});
        transport.setContentDescription(getString(R.string.ftp_mode));
        transport.setStateDescription(getString(protocols[selectedMode[0]]));
        transport.setOnClickListener(view -> {
            if (busy) return;
            FileViewOptions.choose(this, palette, true, R.string.ftp_mode, protocols, selectedMode[0], position -> {
                if (position == selectedMode[0]) return;
                selectedMode[0] = position;
                transport.setText(protocols[position]);
                transport.setStateDescription(getString(protocols[position]));
                String current = port.getText().toString();
                if (position == 1 && current.equals("21")) port.setText("990");
                else if (position != 1 && current.equals("990")) port.setText("21");
            });
        });
        var profiles = new ConnectionForm(this, "ftp", form, palette, worker, () -> busy, saved -> {
            server.setText(saved.host());
            port.setText(Integer.toString(saved.port()));
            username.setText(saved.user());
            password.setText(saved.password());
            selectedMode[0] = saved.mode();
            transport.setText(protocols[saved.mode()]);
            transport.setStateDescription(getString(protocols[saved.mode()]));
        });
        ConnectionForm.add(form, transport);
        form.addView(username);
        form.addView(password);
        status = status();
        if (message != 0) status.setText(message);
        form.addView(status);
        Button connect = ConnectionForm.button(this, palette, R.string.ftps_connect, true, () -> {
            if (busy) return;
            String address = server.getText().toString().trim();
            if (address.startsWith("[") && address.endsWith("]")) address = address.substring(1, address.length() - 1);
            if (!address.matches("[a-zA-Z0-9.:%_-]{1,253}")) {
                server.setError(getString(R.string.ftps_server_invalid));
                return;
            }
            int number;
            try {
                number = Integer.parseInt(port.getText().toString().trim());
                if (number < 1 || number > 65535) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                port.setError(getString(R.string.ftps_port_invalid));
                return;
            }
            if (username.length() == 0) {
                username.setError(getString(R.string.ftps_user_required));
                return;
            }
            host = address;
            initialPort = Integer.toString(number);
            user = username.getText().toString();
            mode = FtpsClient.Mode.values()[selectedMode[0]];
            if (mode == FtpsClient.Mode.PLAIN) {
                new CaptureProtection.DialogBuilder(this).setTitle(R.string.ftp_plain).setMessage(R.string.ftp_warning)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.ftps_connect, (d, which) -> connect(password, number, profiles)).show();
            } else {
                connect(password, number, profiles);
            }
        });
        ConnectionForm.add(form, connect);
        ConnectionForm.add(form, ConnectionForm.button(this, palette, R.string.close, false, this::finish));
    }

    private void connect(EditText password, int number, ConnectionForm profiles) {
        if (busy) return;
        char[] secret = new char[password.length()];
        password.getText().getChars(0, password.length(), secret, 0);
        var profile = profiles.snapshot(host, number, user, "", "", mode.ordinal(), secret, "");
        password.getText().clear();
        FtpsClient session = new FtpsClient(host, number, mode);
        client = session;
        run(session, () -> {
            try {
                session.connect(user, secret);
                var listing = session.list();
                profiles.save(profile);
                return listing;
            } finally {
                Arrays.fill(secret, (char) 0);
            }
        }, items -> {
            client = null;
            RemoteDocumentsProvider.show(this, host, new FtpStorage(session), null);
        }, R.string.ftps_connect_failed);
    }

    private int connectionLabel() {
        return mode == FtpsClient.Mode.PLAIN ? R.string.ftp_plain_connected : R.string.ftps_connected;
    }

    private void showBrowser() {
        root.removeAllViews();
        if (thumbnails != null) thumbnails.close();
        thumbnails = new ThumbnailLoader(this);
        tabs = new BrowserTabs(this, palette, "", folder -> folder.isEmpty() ? host : folder.substring(folder.lastIndexOf('/') + 1),
                () -> !busy && pendingDownload == null,
                folder -> openPath(folder.isEmpty() ? List.of() : List.of(folder.split("/")), items -> {}));
        root.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(palette.panel());
        up = UiControls.icon(this, "←", R.string.back, palette.foreground(), android.graphics.Color.TRANSPARENT, this::navigateUp);
        toolbar.addView(up);
        address = text("", 16);
        address.setPadding(dp(6), dp(4), dp(6), dp(4));
        address.setMaxLines(2);
        address.setEllipsize(android.text.TextUtils.TruncateAt.END);
        address.setAccessibilityHeading(true);
        toolbar.addView(address, new LinearLayout.LayoutParams(0, -2, 1));
        actions = UiControls.icon(this, "⋮", R.string.ftps_actions, palette.foreground(), android.graphics.Color.TRANSPARENT, this::menu);
        toolbar.addView(actions);
        root.addView(toolbar);
        search = UiControls.searchButton(this, palette, () -> SearchDialogs.prompt(this, this::searchRemote));
        var tools = new LinearLayout(this);
        tools.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tools.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        tools.addView(UiControls.icon(this, "⇅", R.string.sort, palette.foreground(), android.graphics.Color.TRANSPARENT,
                this::chooseSort));
        filterButton = UiControls.icon(this, "≡", R.string.filter_label, palette.foreground(),
                android.graphics.Color.TRANSPARENT, this::chooseFilter);
        tools.addView(filterButton);
        tools.addView(UiControls.icon(this, "▦", R.string.view_mode, palette.foreground(), android.graphics.Color.TRANSPARENT,
                () -> { if (!busy) files.chooseLayout(true); }));
        selectAll = UiControls.icon(this, "☑", R.string.select_all, palette.foreground(), android.graphics.Color.TRANSPARENT,
                () -> { if (!busy) files.toggleAll(); });
        tools.addView(selectAll);
        selectionActions = UiControls.icon(this, "⋮", R.string.browser_selection_actions, palette.foreground(), android.graphics.Color.TRANSPARENT,
                this::selectedActions);
        tools.addView(selectionActions);
        root.addView(tools);
        status = status();
        root.addView(status);
        files = new BrowserFiles<>(this, palette, FtpsClient.Entry::name, this::entryDetail, this::entryMime,
                FtpsClient.Entry::directory, entry -> {
            if (busy) return;
            if (entry.directory()) openDirectory(entry.name());
            else showEntryActions(entry);
        }, entry -> { if (!busy) showEntryActions(entry); }, this::thumbnail, this::updateSelection);
        root.addView(files, new LinearLayout.LayoutParams(-1, 0, 1));
        displayPath();
        applyFilter();
    }

    private void displayPath() {
        address.setText(getString(R.string.remote_location, host, String.join("/", path)));
        up.setEnabled(!busy && !path.isEmpty());
    }

    private void applyFilter() {
        visible.clear();
        for (var entry : listing) {
            if (FileViewOptions.matches(filter, entry.directory(), filter >= 2 ? entryMime(entry) : null)) visible.add(entry);
        }
        Comparator<FtpsClient.Entry> byName = Comparator.comparing(FtpsClient.Entry::name, String.CASE_INSENSITIVE_ORDER);
        Comparator<FtpsClient.Entry> by = switch (sort) {
            case 1 -> Comparator.comparingLong(FtpsClient.Entry::size);
            case 2 -> Comparator.comparing(FtpsClient.Entry::modified,
                    Comparator.nullsFirst(Comparator.naturalOrder()));
            case 3 -> Comparator.comparing(entry -> java.util.Objects.toString(entryMime(entry), ""));
            default -> byName;
        };
        if (reverse) by = by.reversed();
        visible.sort(Comparator.comparing((FtpsClient.Entry entry) -> !entry.directory())
                .thenComparing(entry -> sort == 1 && entry.size() < 0 || sort == 2 && entry.modified() == null)
                .thenComparing(by).thenComparing(byName));
        FileViewOptions.filterState(filterButton, filter, palette);
        files.submit(visible);
        status.setText(visible.isEmpty()
                ? getString(listing.isEmpty() ? R.string.no_items : R.string.no_matches)
                : getString(connectionLabel()));
    }

    private String entryDetail(FtpsClient.Entry entry) {
        String detail = entry.directory() ? getString(R.string.folder) : entry.size() < 0
                ? getString(R.string.unknown) : Formatter.formatFileSize(this, entry.size());
        if (entry.modified() != null) detail += " · " + android.text.format.DateFormat.getDateFormat(this).format(Date.from(entry.modified()));
        return detail;
    }

    private String entryMime(FtpsClient.Entry entry) { return entry.directory() ? null : FileTypes.mime(entry.name(), null); }

    private void thumbnail(android.widget.ImageView image, FtpsClient.Entry entry) {
        FtpsClient session = client;
        int generation = directoryGeneration;
        record Key(List<String> path, FtpsClient.Entry entry) {}
        thumbnails.bindStream(image, new Key(List.copyOf(path), entry), entryMime(entry), entry.size(), limit -> {
            try {
                return worker.submit(() -> {
                    if (session == null || generation != directoryGeneration) return null;
                    var buffer = new java.io.ByteArrayOutputStream(limit);
                    try {
                        return session.tryDownload(entry.name(), buffer, limit) ? buffer.toByteArray() : null;
                    } catch (IOException failure) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed() || client != session || busy) return;
                            client = null;
                            showLogin(R.string.ftps_request_failed);
                        });
                        throw failure;
                    }
                }).get(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IOException("Thumbnail interrupted", stopped);
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
                throw new IOException("Thumbnail unavailable", failure);
            }
        });
    }

    private void updateSelection() {
        int count = files.selection().size();
        selectionActions.setEnabled(!busy && count > 0);
        selectionActions.setContentDescription(getString(R.string.selection_actions, count));
        selectAll.setEnabled(!busy && !visible.isEmpty());
        selectAll.setContentDescription(getString(count > 0 && count == visible.size() ? R.string.clear_selection : R.string.select_all));
    }

    private void selectedActions() {
        var selected = files.selection();
        if (busy || selected.isEmpty()) return;
        String[] labels = {getString(R.string.delete), getString(R.string.clear_selection)};
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(getString(R.string.selection_actions, selected.size())), labels,
                (dialog, which) -> {
                    if (which == 1) { files.clearSelection(); return; }
                    new CaptureProtection.DialogBuilder(this).setMessage(R.string.ftps_delete_selected).setNegativeButton(R.string.cancel, null)
                            .setPositiveButton(R.string.delete, (confirmation, action) -> {
                                var session = client;
                                run(session, () -> {
                                    boolean failed = false;
                                    for (var entry : selected) failed |= !session.delete(entry);
                                    return new ListingUpdate(failed ? R.string.remote_partial : 0, session.list());
                                }, result -> {
                                    setListing(result.entries());
                                    if (result.errorMessage() != 0) status.setText(result.errorMessage());
                                }, R.string.ftps_change_unknown);
                            }).show();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void searchRemote(String query) {
        FtpsClient session = client;
        if (!connected || busy || session == null) return;
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        AlertDialog progress = new CaptureProtection.DialogBuilder(this).setTitle(R.string.search_recursive).setMessage(R.string.loading)
                .setNegativeButton(R.string.cancel, (dialog, which) -> cancelled.set(true)).create();
        progress.setOnCancelListener(dialog -> cancelled.set(true));
        progress.show();
        run(session, () -> {
            try {
                return session.search(query, () -> {
                    if (cancelled.get()) throw new android.os.OperationCanceledException();
                });
            } catch (android.os.OperationCanceledException stopped) {
                return null;
            } finally {
                runOnUiThread(() -> {
                    if (progress.isShowing()) progress.dismiss();
                });
            }
        }, result -> {
            applyFilter();
            if (!cancelled.get() && result != null) SearchDialogs.showResults(this, result, this::openSearchResult);
        }, R.string.ftps_request_failed);
    }

    private void openSearchResult(FolderSearch.Match<FtpsClient.Entry> match) {
        if (match.entry().directory()) {
            openDirectory(List.of(match.entry().id().split("/")), items -> {});
            return;
        }
        if (match.parent().id().isEmpty()) showEntryActions(match.entry().value());
        else openDirectory(List.of(match.parent().id().split("/")), items -> {
            for (FtpsClient.Entry item : items) {
                if (!item.directory() && item.name().equals(match.entry().name())) {
                    showEntryActions(item);
                    return;
                }
            }
            Toast.makeText(this, R.string.error, Toast.LENGTH_SHORT).show();
        });
    }

    private void openDirectory(String name) {
        openDirectory(List.of(name), items -> {});
    }

    private void openDirectory(List<String> folders, Consumer<List<FtpsClient.Entry>> afterOpen) {
        var target = new ArrayList<>(path);
        target.addAll(folders);
        openPath(target, afterOpen);
    }

    private void openPath(List<String> target, Consumer<List<FtpsClient.Entry>> afterOpen) {
        if (busy) return;
        saveScroll();
        FtpsClient session = client;
        var source = List.copyOf(path);
        int prefix = 0;
        while (prefix < source.size() && prefix < target.size() && source.get(prefix).equals(target.get(prefix))) prefix++;
        int common = prefix;
        directoryGeneration++;
        run(session, () -> {
            for (int index = source.size(); index > common; index--) session.up();
            for (String folder : target.subList(common, target.size())) session.enter(folder);
            return session.list();
        }, items -> {
            files.clearSelection();
            path.clear();
            path.addAll(target);
            tabs.update(String.join("/", path));
            setListing(items);
            restoreScroll();
            afterOpen.accept(items);
        }, R.string.ftps_request_failed);
    }

    private void navigateUp() {
        if (busy || path.isEmpty()) return;
        openPath(List.copyOf(path).subList(0, path.size() - 1), items -> {});
    }

    private void setListing(List<FtpsClient.Entry> entries) {
        listing = entries;
        displayPath();
        applyFilter();
    }

    private boolean rememberScroll() {
        return getSharedPreferences("settings", 0).getBoolean("remember_scroll", true);
    }

    private void saveScroll() {
        if (rememberScroll()) scrollPositions.save(String.join("/", path), files.list(), index -> visible.get(index).name());
    }

    private void restoreScroll() {
        if (rememberScroll()) scrollPositions.restore(String.join("/", path), files.list(), index -> visible.get(index).name());
        else files.list().setSelection(0);
    }

    private void menu() {
        String[] labels = {getString(R.string.refresh), getString(R.string.sort),
                getString(R.string.create), getString(R.string.ftps_upload), getString(R.string.close)};
        UiControls.menu(new CaptureProtection.DialogBuilder(this), labels, (dialog, which) -> {
            switch (which) {
                case 0 -> {
                    FtpsClient session = client;
                    run(session, session::list, this::setListing, R.string.ftps_request_failed);
                }
                case 1 -> chooseSort();
                case 2 -> createDirectory();
                case 3 -> chooseUpload();
                case 4 -> finish();
            }
        }).show();
    }

    private void chooseSort() {
        if (busy) return;
        FileViewOptions.sort(this, palette, true, FileViewOptions.SORT_FIELDS, sort, reverse, which -> {
            saveScroll();
            sort = which / 2;
            reverse = (which & 1) != 0;
            applyFilter();
            restoreScroll();
        });
    }

    private void chooseFilter() {
        if (busy) return;
        FileViewOptions.filter(this, palette, true, filter, option -> {
            filter = option;
            applyFilter();
            files.list().setSelection(0);
        });
    }

    private void createDirectory() {
        EditText input = field(R.string.folder_name, "", android.text.InputType.TYPE_CLASS_TEXT);
        AlertDialog dialog = new CaptureProtection.DialogBuilder(this).setTitle(R.string.create).setView(input)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString().trim();
            if (!FtpsClient.validName(name)) {
                input.setError(getString(R.string.zip_bad_name));
                return;
            }
            dialog.dismiss();
            FtpsClient session = client;
            run(session, () -> {
                session.makeDirectory(name);
                return session.list();
            }, this::setListing, R.string.ftps_request_failed);
        });
    }

    private void showEntryActions(FtpsClient.Entry entry) {
        var items = new java.util.LinkedHashMap<Integer, Runnable>();
        if (entry.directory()) {
            items.put(R.string.ftps_open_folder, () -> openDirectory(entry.name()));
            items.put(R.string.new_tab, () -> tabs.duplicate(RemoteStorage.child(String.join("/", path), entry.name())));
        } else {
            ContainerPreview.Kind kind = ContainerPreview.kind(entry.name());
            if (kind != null && entry.size() >= 0 && entry.size() <= kind.limit) {
                items.put(R.string.ftps_preview, () -> preview(entry, kind));
            }
            items.put(R.string.ftps_download, () -> chooseDownload(entry));
        }
        items.put(R.string.properties, () -> showProperties(entry));
        items.put(R.string.select_action, () -> files.select(entry));
        items.put(R.string.rename, () -> rename(entry));
        items.put(R.string.delete, () -> confirmDelete(entry));
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(entry.name()), items).show();
    }

    private void showProperties(FtpsClient.Entry entry) {
        var details = new ItemProperties(this, entry.name(), entry.directory(), FileTypes.mime(entry.name(), null));
        details.add(R.string.property_location, "/" + String.join("/", path));
        details.add(R.string.property_source, host);
        details.add(R.string.ftp_mode, getString(connectionLabel()));
        details.add(R.string.sort_size, ItemProperties.size(this, entry.size()));
        if (entry.modified() != null) details.modified(entry.modified().toEpochMilli());
        details.dialog().setPositiveButton(R.string.ok, null).show();
    }

    private void rename(FtpsClient.Entry entry) {
        EditText input = field(R.string.ftps_new_name, entry.name(), android.text.InputType.TYPE_CLASS_TEXT);
        input.setSelectAllOnFocus(true);
        AlertDialog dialog = new CaptureProtection.DialogBuilder(this).setTitle(R.string.rename).setView(input)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String newName = input.getText().toString();
            if (!FtpsClient.validName(newName)) {
                input.setError(getString(R.string.zip_bad_name));
                return;
            }
            dialog.dismiss();
            if (entry.name().equals(newName)) return;
            FtpsClient session = client;
            updateRemoteListing(session, () -> switch (session.rename(entry.name(), newName)) {
                case RENAMED -> 0;
                case NAME_TAKEN -> R.string.ftps_name_taken;
                case REJECTED -> R.string.error;
            });
        });
    }

    private void confirmDelete(FtpsClient.Entry entry) {
        new CaptureProtection.DialogBuilder(this).setTitle(entry.name())
                .setMessage(entry.directory() ? R.string.ftps_delete_folder_confirm : R.string.delete_confirm)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    FtpsClient session = client;
                    updateRemoteListing(session, () -> session.delete(entry) ? 0 : R.string.error);
                }).show();
    }

    private record ListingUpdate(int errorMessage, List<FtpsClient.Entry> entries) {}

    private void updateRemoteListing(FtpsClient session, Task<Integer> mutation) {
        run(session, () -> {
            int errorMessage = mutation.run();
            return new ListingUpdate(errorMessage, errorMessage == 0 ? session.list() : null);
        }, result -> {
            if (result.entries() != null) {
                setListing(result.entries());
            } else {
                applyFilter();
                new CaptureProtection.DialogBuilder(this).setMessage(result.errorMessage()).setPositiveButton(R.string.ok, null).show();
            }
        }, R.string.ftps_change_unknown);
    }

    private void chooseDownload(FtpsClient.Entry entry) {
        if (busy || pendingDownload != null) return;
        pendingDownload = entry;
        String mime = java.util.Objects.toString(ContainerPreview.mime(entry.name()), "application/octet-stream");
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime).putExtra(Intent.EXTRA_TITLE, entry.name());
        try { startActivityForResult(pick, SAVE); }
        catch (RuntimeException failure) { pendingDownload = null; status.setText(R.string.error); }
    }

    private void chooseUpload() {
        new CaptureProtection.DialogBuilder(this).setTitle(R.string.ftps_upload).setMessage(R.string.ftps_upload_note)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, (d, which) -> {
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                    try { startActivityForResult(pick, UPLOAD); }
                    catch (RuntimeException failure) { status.setText(R.string.error); }
                }).show();
    }

    @Override protected void onActivityResult(int request, int outcome, Intent data) {
        super.onActivityResult(request, outcome, data);
        FtpsClient.Entry pending = pendingDownload;
        if (request == SAVE) pendingDownload = null;
        if (outcome != RESULT_OK || !connected || busy || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) return;
        FtpsClient session = client;
        if (request == SAVE && pending != null) {
            transfer = new TransferProgress(this, false, 1);
            var progress = transfer;
            progress.item(0, pending.name());
            run(session, () -> {
                try (OutputStream output = getContentResolver().openOutputStream(uri, "w")) {
                    if (output == null) throw new IOException("Cannot write file");
                    session.download(pending.name(), new java.io.FilterOutputStream(output) {
                        long written;
                        @Override public void write(byte[] data, int start, int length) throws IOException {
                            RemoteStorage.checkCancelled(progress::cancelled);
                            out.write(data, start, length);
                            progress.bytes(written += length);
                        }
                    }, Long.MAX_VALUE);
                } catch (Exception failure) {
                    try { android.provider.DocumentsContract.deleteDocument(getContentResolver(), uri); }
                    catch (Exception ignored) { }
                    throw failure;
                }
                return true;
            }, ignored -> status.setText(R.string.ftps_downloaded), R.string.ftps_download_failed);
        } else if (request == UPLOAD) {
            transfer = new TransferProgress(this, false, 1);
            var progress = transfer;
            progress.item(0, getString(R.string.transfer_copying));
            run(session, () -> {
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("Cannot read file");
                    session.uploadUnique(new java.io.FilterInputStream(input) {
                        long sent;
                        @Override public int read(byte[] data, int start, int length) throws IOException {
                            RemoteStorage.checkCancelled(progress::cancelled);
                            int count = in.read(data, start, length);
                            if (count > 0) progress.bytes(sent += count);
                            return count;
                        }
                    });
                }
                return session.list();
            }, items -> {
                setListing(items);
                status.setText(R.string.ftps_uploaded);
            }, R.string.ftps_upload_failed);
        }
    }

    private record Preview(String text, Bitmap image) {}

    private void preview(FtpsClient.Entry entry, ContainerPreview.Kind kind) {
        FtpsClient session = client;
        run(session, () -> {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(Math.min(kind.limit, (int) entry.size()));
            session.download(entry.name(), bytes, kind.limit);
            byte[] data = bytes.toByteArray();
            try {
                if (kind == ContainerPreview.Kind.IMAGE) return new Preview(null, ContainerPreview.decodeImage(data, 1600));
                String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
                return new Preview(text, null);
            } catch (IOException invalid) {
                return new Preview(null, null);
            } finally {
                Arrays.fill(data, (byte) 0);
            }
        }, preview -> {
            status.setText(connectionLabel());
            AlertDialog.Builder dialog = new CaptureProtection.DialogBuilder(this).setTitle(entry.name())
                    .setPositiveButton(R.string.close, null);
            if (preview.image() != null) {
                var image = new ZoomImageView(this);
                image.setContentDescription(entry.name());
                image.setImageBitmap(preview.image());
                FrameLayout frame = new FrameLayout(this);
                frame.addView(image, new FrameLayout.LayoutParams(-1, getResources().getDisplayMetrics().heightPixels / 2));
                dialog.setView(frame);
            } else if (preview.text() == null) dialog.setMessage(R.string.container_preview_error);
            else if (preview.text().isEmpty()) dialog.setMessage(R.string.container_empty_file);
            else dialog.setMessage(preview.text());
            dialog.show();
        }, R.string.ftps_request_failed);
    }

    private interface Task<T> { T run() throws Exception; }

    private <T> void run(FtpsClient session, Task<T> task, Consumer<T> complete, int failureMessage) {
        if (busy || session == null) return;
        busy = true;
        status.setText(R.string.loading);
        if (connected) {
            up.setEnabled(false);
            actions.setEnabled(false);
            search.setEnabled(false);
            tabs.enableTabs(false);
            updateSelection();
        }
        worker.execute(() -> {
            try {
                T result = task.run();
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing() || client != session) return;
                    if (transfer != null) {
                        transfer.dismiss();
                        transfer = null;
                    }
                    busy = false;
                    if (connected) {
                        up.setEnabled(!path.isEmpty());
                        actions.setEnabled(true);
                        search.setEnabled(true);
                        tabs.enableTabs(true);
                        updateSelection();
                    }
                    complete.accept(result);
                });
            } catch (Exception failure) {
                session.close();
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing() || client != session) return;
                    if (transfer != null) {
                        transfer.dismiss();
                        transfer = null;
                    }
                    client = null;
                    busy = false;
                    showLogin(failureMessage);
                });
            }
        });
    }

    private EditText field(int hint, String initial, int type) {
        EditText input = new EditText(this);
        input.setInputType(type);
        input.setSingleLine(true);
        input.setTextColor(palette.foreground());
        input.setHintTextColor(palette.muted());
        input.setHint(hint);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setText(initial);
        return input;
    }

    private TextView status() {
        TextView label = text("", 14);
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return label;
    }

    private TextView text(String label, int size) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextColor(palette.foreground());
        view.setTextSize(size);
        view.setPadding(dp(12), dp(8), dp(12), dp(8));
        return view;
    }

    private Button button(int label, Runnable callback) {
        return UiControls.text(this, getText(label), palette.foreground(), palette.tile(), palette.accent(), callback);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override public void onBackPressed() {
        if (connected && !busy && !path.isEmpty()) navigateUp();
        else super.onBackPressed();
    }

    @Override protected void onResume() {
        super.onResume();
        if (files != null) files.refreshThumbnails();
    }

    @Override protected void onStop() {
        if (thumbnails != null) thumbnails.clear();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (transfer != null) transfer.stop();
        if (thumbnails != null) thumbnails.close();
        if (client != null) client.close();
        worker.shutdownNow();
        super.onDestroy();
    }
}



