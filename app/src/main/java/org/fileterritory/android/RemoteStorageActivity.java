package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class RemoteStorageActivity extends Activity {
    static final String SMB = "smb";
    static final String SSH = "ssh";
    private static final int SAVE = 61;
    private static final int UPLOAD = 62, PRIVATE_KEY = 63;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final FolderScroll<String, String> scroll = new FolderScroll<>();
    private Appearance.Palette palette;
    private LinearLayout root;
    private TextView location, status;
    private Button up, search, refresh, actions, keyButton;
    private EditText passwordField;
    private BrowserFiles<RemoteStorage.Entry> files;
    private BrowserTabs tabs;
    private Button selectionActions, selectAll;
    private ThumbnailLoader thumbnails;
    private RemoteStorage remote;
    private List<RemoteStorage.Entry> entries = List.of();
    private List<RemoteStorage.Entry> listing = List.of();
    private Button filterButton;
    private int filter;
    private String folder = "", serverLabel = "";
    private boolean smb, sshMode, busy;
    private int sort;
    private boolean descending;
    private com.jcraft.jsch.Session ssh;
    private SshTerminal terminal;
    private Uri identity;
    private String uploadFolder;
    private List<Download> move = List.of();
    private record Download(String path, RemoteStorage.Entry entry) {}
    private Download pending;
    private TransferProgress transfer;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        smb = getIntent().getBooleanExtra(SMB, false);
        sshMode = !smb && getIntent().getBooleanExtra(SSH, false);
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
        String cloud = getIntent().getStringExtra("cloud");
        if (cloud == null) showLogin();
        else cloudLogin(cloud);
    }

    private void cloudLogin(String kind) {
        boolean s3 = kind.equals("S3");
        var viewport = new ScrollView(this);
        var form = UiControls.column(this, 520);
        form.setOrientation(LinearLayout.VERTICAL);
        int gap = UiControls.dp(this, 20);
        form.setPadding(gap, gap, gap, gap);
        viewport.addView(form, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        root.addView(viewport);
        var title = text(kind + " · " + getString(R.string.property_read_only));
        title.setTextSize(22);
        title.setAccessibilityHeading(true);
        form.addView(title);
        EditText url = field(R.string.ftps_server, "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        url.setHint(s3 ? "https://bucket.s3.us-east-1.amazonaws.com/" : "https://example.org/dav/");
        EditText region = field(R.string.ftps_server, "us-east-1", InputType.TYPE_CLASS_TEXT);
        region.setHint(getString(R.string.cloud_region));
        region.setContentDescription(getString(R.string.cloud_region));
        EditText user = field(R.string.ftps_user, "", InputType.TYPE_CLASS_TEXT);
        EditText password = field(R.string.ftps_password, "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (s3) {
            user.setHint(R.string.cloud_access);
            password.setHint(R.string.cloud_secret);
        }
        passwordField = password;
        var profiles = new ConnectionForm(this, kind, form, palette, worker, () -> busy, saved -> {
            url.setText(saved.host());
            user.setText(saved.user());
            region.setText(saved.endpoint());
            password.setText(saved.password());
        });
        form.addView(url);
        if (s3) form.addView(region);
        form.addView(user);
        form.addView(password);
        TextView status = text("");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(status);
        Button connect = ConnectionForm.button(this, palette, R.string.ftps_connect, true, () -> {});
        ConnectionForm.add(form, connect);
        ConnectionForm.add(form, ConnectionForm.button(this, palette, R.string.close, false, this::finish));
        connect.setOnClickListener(v -> {
            if (busy) return;
            String endpoint = url.getText().toString().trim();
            String area = s3 ? region.getText().toString().trim() : "";
            String login = user.getText().toString().trim();
            String secret = password.getText().toString();
            var parsed = Uri.parse(endpoint);
            if (!"https".equals(parsed.getScheme()) || parsed.getHost() == null || parsed.getUserInfo() != null
                    || parsed.getQuery() != null || parsed.getFragment() != null) {
                url.setError(getString(R.string.ftps_server_invalid));
                return;
            }
            char[] chars = secret.toCharArray();
            var profile = profiles.snapshot(endpoint, parsed.getPort() < 0 ? 443 : parsed.getPort(), login, area, "", 0, chars, "");
            Arrays.fill(chars, (char) 0);
            busy = true;
            connect.setEnabled(false);
            status.setText(R.string.loading);
            worker.execute(() -> {
                CloudStorage storage = null;
                try {
                    storage = new CloudStorage(this, endpoint, s3 ? area : null, login, secret);
                    storage.list("");
                    profiles.save(profile);
                    var opened = storage;
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) closeAsync(opened);
                        else RemoteDocumentsProvider.show(this, kind + " · " + parsed.getHost(), opened, null);
                    });
                } catch (IOException | RuntimeException | LinkageError error) {
                    if (storage != null) closeAsync(storage);
                    runOnUiThread(() -> {
                        busy = false;
                        connect.setEnabled(true);
                        status.setText(R.string.error);
                    });
                }
            });
        });
    }

    private void showLogin() {
        ScrollView viewport = new ScrollView(this);
        LinearLayout form = UiControls.column(this, 520);
        form.setOrientation(LinearLayout.VERTICAL);
        int inset = UiControls.dp(this, 20);
        form.setPadding(inset, inset, inset, inset);
        viewport.addView(form, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        root.addView(viewport);
        TextView heading = text(getString(smb ? R.string.smb_title : sshMode ? R.string.ssh_title : R.string.sftp_title));
        heading.setTextSize(22);
        heading.setAccessibilityHeading(true);
        form.addView(heading);
        form.addView(text(getString(smb ? R.string.smb_connection_note : R.string.sftp_connection_note)));
        EditText host = field(R.string.ftps_server, "", InputType.TYPE_CLASS_TEXT);
        EditText port = field(R.string.ftps_port, smb ? "445" : "22", InputType.TYPE_CLASS_NUMBER);
        EditText user = field(R.string.ftps_user, "", InputType.TYPE_CLASS_TEXT);
        EditText password = field(R.string.ftps_password, "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passwordField = password;
        EditText shareOrKey = field(smb ? R.string.smb_share : R.string.sftp_fingerprint, "", InputType.TYPE_CLASS_TEXT);
        EditText domain = smb ? field(R.string.smb_domain, "", InputType.TYPE_CLASS_TEXT) : null;
        var profiles = new ConnectionForm(this, smb ? "smb" : sshMode ? "ssh" : "sftp", form, palette,
                worker, () -> busy, saved -> {
                    host.setText(saved.host());
                    port.setText(Integer.toString(saved.port()));
                    user.setText(saved.user());
                    shareOrKey.setText(saved.endpoint());
                    if (domain != null) domain.setText(saved.domain());
                    if (!smb) chooseIdentity(saved.identity().isEmpty() ? null : Uri.parse(saved.identity()));
                    password.setText(saved.password());
                });
        form.addView(host);
        form.addView(port);
        form.addView(shareOrKey);
        if (domain != null) form.addView(domain);
        form.addView(user);
        if (!smb) {
            keyButton = UiControls.text(this, getText(R.string.sftp_choose_identity), palette.foreground(), palette.tile(),
                    palette.accent(), () -> {
                        if (busy) return;
                        if (identity != null) { chooseIdentity(null); return; }
                        pickDocument(PRIVATE_KEY, false);
                    });
            ConnectionForm.add(form, keyButton);
        }
        form.addView(password);
        TextView feedback = text("");
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(feedback);
        Button connect = ConnectionForm.button(this, palette, R.string.ftps_connect, true, () -> {});
        ConnectionForm.add(form, connect);
        ConnectionForm.add(form, ConnectionForm.button(this, palette, R.string.close, false, this::finish));
        connect.setOnClickListener(view -> {
            if (busy) return;
            String hostname = host.getText().toString().trim();
            if (!hostname.matches("[a-zA-Z0-9._:-]{1,253}")) {
                host.setError(getString(R.string.ftps_server_invalid));
                return;
            }
            int number;
            try { number = Integer.parseInt(port.getText().toString()); }
            catch (NumberFormatException invalid) { number = 0; }
            if (number < 1 || number > 65535) {
                port.setError(getString(R.string.ftps_port_invalid));
                return;
            }
            String username = user.getText().toString().trim();
            if (username.isEmpty() || username.chars().anyMatch(Character::isISOControl)) {
                user.setError(getString(R.string.ftps_user_required));
                return;
            }
            String endpoint = shareOrKey.getText().toString().trim();
            byte[] fingerprint = null;
            if (smb) {
                if (!RemoteStorage.validName(endpoint)) {
                    shareOrKey.setError(getString(R.string.smb_share));
                    return;
                }
            } else {
                if (endpoint.isEmpty()) {
                    int remotePort = number;
                    busy = true;
                    connect.setEnabled(false);
                    feedback.setText(R.string.loading);
                    worker.execute(() -> {
                        String observed = null;
                        try { observed = SshConnection.discoverFingerprint(hostname, remotePort, username); }
                        catch (IOException ignored) {}
                        String discovered = observed;
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            busy = false;
                            connect.setEnabled(true);
                            feedback.setText(discovered == null ? getString(R.string.remote_connect_failed) : "");
                            if (discovered == null || !hostname.equals(host.getText().toString().trim())
                                    || !Integer.toString(remotePort).equals(port.getText().toString())
                                    || shareOrKey.length() != 0) return;
                            var trust = new CaptureProtection.DialogBuilder(this).setTitle(R.string.sftp_fingerprint)
                                    .setMessage(getString(R.string.sftp_connection_note) + "\n\n" + discovered)
                                    .setNegativeButton(R.string.cancel, null)
                                    .setPositiveButton(R.string.ftps_connect, (dialog, which) -> {
                                        shareOrKey.setText(discovered);
                                        connect.performClick();
                                    }).create();
                            trust.show();
                        });
                    });
                    return;
                }
                try { fingerprint = SftpStorage.fingerprint(endpoint); }
                catch (IllegalArgumentException invalid) {
                    shareOrKey.setError(getString(R.string.sftp_fingerprint_invalid));
                    return;
                }
            }
            String domainName = domain == null ? "" : domain.getText().toString().trim();
            var input = password.getText();
            Uri selectedIdentity = identity;
            if (input.length() == 0 && selectedIdentity == null) {
                password.setError(getString(R.string.ftps_password));
                return;
            }
            char[] secret = new char[input.length()];
            input.getChars(0, input.length(), secret, 0);
            var profile = profiles.snapshot(hostname, number, username, endpoint, domainName, 0, secret,
                    selectedIdentity == null ? "" : selectedIdentity.toString());
            input.clear();
            busy = true;
            connect.setEnabled(false);
            if (keyButton != null) keyButton.setEnabled(false);
            feedback.setText(R.string.loading);
            int remotePort = number;
            byte[] key = fingerprint;
            worker.execute(() -> {
                RemoteStorage connection = null;
                com.jcraft.jsch.Session secureSession = null;
                List<RemoteStorage.Entry> listing = null;
                int result = R.string.remote_connect_failed;
                byte[] identityBytes = null;
                try {
                    if (selectedIdentity != null) {
                        try (var file = getContentResolver().openInputStream(selectedIdentity)) {
                            if (file == null) throw new IOException("Missing SSH key");
                            identityBytes = file.readNBytes(65_537);
                            if (identityBytes.length == 0 || identityBytes.length > 65_536) throw new IOException("Invalid SSH key size");
                        }
                    }
                    if (sshMode) secureSession = SshConnection.connect(hostname, remotePort, username, secret, key, identityBytes);
                    else {
                        connection = smb ? SmbStorage.connect(hostname, remotePort, endpoint, domainName, username, secret)
                                : SftpStorage.connect(hostname, remotePort, username, secret, key, identityBytes);
                        listing = connection.list(connection instanceof SftpStorage sftp ? sftp.home() : "");
                    }
                    profiles.save(profile);
                } catch (SftpStorage.KeyMismatch rejected) {
                    result = R.string.sftp_key_mismatch;
                } catch (IOException | RuntimeException | LinkageError failure) {
                    if (connection != null) connection.close();
                    connection = null;
                } finally {
                    Arrays.fill(secret, '\0');
                    if (identityBytes != null) Arrays.fill(identityBytes, (byte) 0);
                }
                RemoteStorage session = connection;
                var authenticated = secureSession;
                List<RemoteStorage.Entry> initial = listing;
                int message = result;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        if (session != null) closeAsync(session);
                        if (authenticated != null) closeSsh(authenticated);
                        return;
                    }
                    busy = false;
                    if (session == null && authenticated == null) {
                        feedback.setText(message);
                        connect.setEnabled(true);
                        if (keyButton != null) keyButton.setEnabled(true);
                        return;
                    }
                    remote = session;
                    ssh = authenticated;
                    identity = null;
                    serverLabel = smb ? hostname + "/" + endpoint : hostname;
                    if (ssh != null) showSshWorkspace();
                    else {
                        remote = null;
                        RemoteDocumentsProvider.show(this, serverLabel, session, null);
                    }
                });
            });
        });
    }

    private void showSshWorkspace() {
        root.removeAllViews();
        var content = UiControls.column(this, 520);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = UiControls.dp(this, 16);
        content.setPadding(padding, padding, padding, padding);
        var heading = text(serverLabel);
        heading.setAccessibilityHeading(true);
        heading.setTextSize(21);
        content.addView(heading);
        var state = text(getString(R.string.remote_connected));
        content.addView(state);
        sshCard(content, R.string.ssh_terminal, R.string.ssh_terminal_note, this::openTerminal);
        sshCard(content, R.string.ssh_files, R.string.ssh_files_note,
                () -> connectFiles(state));
        var scroll = new ScrollView(this);
        scroll.addView(content, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.requestApplyInsets();
    }

    private Button sshCard(LinearLayout content, int title, int subtitle, Runnable action) {
        var card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Appearance.card(this, palette, Appearance.effects(this)));
        var button = UiControls.text(this, getText(title), palette.foreground(), android.graphics.Color.TRANSPARENT, palette.accent(), action);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(title == R.string.ssh_terminal ? R.drawable.ic_ui_terminal
                : R.drawable.ic_ui_folder, 0, R.drawable.ic_ui_next, 0);
        button.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(palette.accent()));
        button.setCompoundDrawablePadding(UiControls.dp(this, 12));
        card.addView(button);
        card.addView(text(getString(subtitle)));
        var layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = UiControls.dp(this, 8);
        content.addView(card, layout);
        return button;
    }

    private void connectFiles(TextView feedback) {
        if (busy || ssh == null) return;
        busy = true;
        feedback.setText(R.string.loading);
        var session = ssh;
        worker.execute(() -> {
            SftpStorage channel = null;
            try {
                channel = SftpStorage.attach(session);
                channel.list(channel.home());
                var opened = channel;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) { closeAsync(opened); return; }
                    ssh = null;
                    try {
                        RemoteDocumentsProvider.show(this, serverLabel, opened, session);
                    } catch (RuntimeException failure) {
                        busy = false;
                        feedback.setText(R.string.ssh_files_failed);
                    }
                });
            } catch (IOException | RuntimeException failure) {
                if (channel != null) channel.close();
                runOnUiThread(() -> {
                    busy = false;
                    if (!isFinishing() && !isDestroyed()) feedback.setText(R.string.ssh_files_failed);
                });
            }
        });
    }

    private void openTerminal() {
        if (ssh == null || !ssh.isConnected()) {
            new CaptureProtection.DialogBuilder(this).setMessage(R.string.ssh_disconnected).setPositiveButton(R.string.ok, null).show();
            return;
        }
        if (terminal == null || terminal.ended()) {
            if (terminal != null) terminal.close();
            terminal = new SshTerminal(this, ssh, serverLabel);
        } else terminal.show();
    }

    private void showBrowser(List<RemoteStorage.Entry> initial) {
        root.removeAllViews();
        tabs = new BrowserTabs(this, palette, folder, path -> path.isEmpty() ? serverLabel : path.substring(path.lastIndexOf('/') + 1),
                () -> !busy && pending == null && uploadFolder == null, target -> navigate(target, null));
        root.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        up = icon("←", R.string.back, this::navigateUp);
        toolbar.addView(up);
        location = text("");
        location.setAccessibilityHeading(true);
        location.setMaxLines(2);
        toolbar.addView(location, new LinearLayout.LayoutParams(0, -2, 1));
        refresh = icon("↻", R.string.refresh, () -> navigate(folder, null));
        toolbar.addView(refresh);
        if (sshMode) toolbar.addView(icon(">_", R.string.ssh_terminal, this::openTerminal));
        actions = icon("⋮", R.string.folder_actions, this::folderActions);
        toolbar.addView(actions);
        root.addView(toolbar);
        search = UiControls.searchButton(this, palette, () -> SearchDialogs.prompt(this, this::searchRemote));
        var tools = new LinearLayout(this);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        tools.addView(icon("⇅", R.string.sort, this::chooseSort));
        filterButton = icon("≡", R.string.filter_label, this::chooseFilter);
        tools.addView(filterButton);
        tools.addView(icon("▦", R.string.view_mode, () -> { if (!busy) files.chooseLayout(true); }));
        selectAll = icon("☑", R.string.select_all, () -> { if (!busy) files.toggleAll(); });
        tools.addView(selectAll);
        selectionActions = icon("⋮", R.string.browser_selection_actions, this::selectedActions);
        tools.addView(selectionActions);
        root.addView(tools);
        status = text("");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);
        thumbnails = new ThumbnailLoader(this);
        files = new BrowserFiles<>(this, palette, RemoteStorage.Entry::name, entry -> entry.directory()
                ? getString(R.string.folder) : ItemProperties.size(this, entry.size()), this::remoteMime,
                RemoteStorage.Entry::directory, entry -> {
            if (busy) return;
            if (entry.directory()) navigate(RemoteStorage.child(folder, entry.name()), null);
            else entryActions(entry);
        }, entry -> { if (!busy) entryActions(entry); }, this::thumbnail, this::updateSelection);
        root.addView(files, new LinearLayout.LayoutParams(-1, 0, 1));
        showEntries(initial);
        setBusy(false);
    }

    private void showEntries(List<RemoteStorage.Entry> listing) {
        this.listing = listing;
        Comparator<RemoteStorage.Entry> byName = Comparator.comparing(RemoteStorage.Entry::name, String.CASE_INSENSITIVE_ORDER);
        Comparator<RemoteStorage.Entry> order = switch (sort) {
            case 1 -> Comparator.comparingLong(RemoteStorage.Entry::size);
            case 2 -> Comparator.comparingLong(RemoteStorage.Entry::modified);
            case 3 -> Comparator.comparing(entry -> java.util.Objects.toString(remoteMime(entry), ""));
            default -> byName;
        };
        if (descending) order = order.reversed();
        entries = listing.stream().filter(entry -> FileViewOptions.matches(filter, entry.directory(),
                filter >= 2 ? remoteMime(entry) : null)).sorted(Comparator.comparing((RemoteStorage.Entry entry) -> !entry.directory())
                .thenComparing(entry -> sort == 1 && entry.size() < 0 || sort == 2 && entry.modified() <= 0)
                .thenComparing(order).thenComparing(byName)).toList();
        FileViewOptions.filterState(filterButton, filter, palette);
        files.submit(entries);
        location.setText(getString(R.string.remote_location, serverLabel, folder));
        status.setText(listingStatus());
        if (rememberScroll()) scroll.restore(folder, files.list(), index -> entries.get(index).name());
        else files.list().setSelection(0);
    }

    private void chooseSort() {
        if (busy) return;
        FileViewOptions.sort(this, palette, true, FileViewOptions.SORT_FIELDS, sort, descending, option -> {
            if (rememberScroll()) scroll.save(folder, files.list(), index -> entries.get(index).name());
            sort = option / 2;
            descending = (option & 1) != 0;
            showEntries(listing);
        });
    }

    private void chooseFilter() {
        if (busy) return;
        FileViewOptions.filter(this, palette, true, filter, option -> {
            filter = option;
            showEntries(listing);
        });
    }

    private int listingStatus() {
        return listing.isEmpty() ? R.string.no_items : entries.isEmpty() ? R.string.no_matches : R.string.remote_connected;
    }

    private boolean rememberScroll() {
        return getSharedPreferences("settings", 0).getBoolean("remember_scroll", true);
    }

    private void navigateUp() {
        if (!folder.isEmpty()) navigate(parent(folder), null);
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private void navigate(String target, String inspect) {
        if (busy || remote == null) return;
        if (rememberScroll()) scroll.save(folder, files.list(), index -> entries.get(index).name());
        runRemote(() -> remote.list(target), result -> {
            if (!folder.equals(target)) files.clearSelection();
            folder = target;
            tabs.update(folder);
            showEntries(result);
            up.setEnabled(!folder.isEmpty());
            if (inspect != null) result.stream().filter(entry -> entry.name().equals(inspect))
                    .findFirst().ifPresent(this::entryActions);
        });
    }

    private void entryActions(RemoteStorage.Entry entry) {
        Download item = member(entry);
        int[] commands = {entry.directory() ? R.string.ftps_open_folder : R.string.ftps_download,
                R.string.properties, R.string.rename, R.string.cut, R.string.delete,
                R.string.select_action, R.string.new_tab};
        var handlers = List.<Runnable>of(
                () -> { if (entry.directory()) navigate(item.path(), null); else save(entry); },
                () -> properties(entry),
                () -> promptName(R.string.rename, entry.name(), name -> {
                    if (!entry.name().equals(name)) mutate(() -> remote.rename(item.path(), RemoteStorage.child(parent(item.path()), name)));
                }),
                () -> stageMove(List.of(item)), () -> confirmDelete(List.of(item)), () -> files.select(entry),
                () -> tabs.duplicate(item.path()));
        int count = entry.directory() ? commands.length : commands.length - 1;
        menu(entry.name(), Arrays.copyOf(commands, count), handlers.subList(0, count));
    }

    private String remoteMime(RemoteStorage.Entry entry) { return entry.directory() ? null : FileTypes.mime(entry.name(), null); }

    private void thumbnail(android.widget.ImageView image, RemoteStorage.Entry entry) {
        Download item = member(entry);
        thumbnails.bindStream(image, item, remoteMime(entry), entry.size(), limit -> {
            try {
                return worker.submit(() -> {
                    try (var input = remote.open(item.path())) { return input.readNBytes(limit + 1); }
                }).get(2L * RemoteStorage.TIMEOUT_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IOException("Thumbnail interrupted", stopped);
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
                throw new IOException("Thumbnail unavailable", failure);
            }
        });
    }

    private void updateSelection() {
        List<RemoteStorage.Entry> marked = files == null ? List.of() : files.selection();
        selectionActions.setEnabled(!busy && !marked.isEmpty());
        selectionActions.setContentDescription(getString(R.string.selection_actions, marked.size()));
        boolean all = !entries.isEmpty() && entries.size() == marked.size();
        selectAll.setContentDescription(getString(all ? R.string.clear_selection : R.string.select_all));
        selectAll.setEnabled(!busy && !entries.isEmpty());
    }

    private void selectedActions() {
        List<Download> selected = files.selection().stream().map(this::member).toList();
        if (busy || selected.isEmpty()) return;
        menu(getString(R.string.selection_actions, selected.size()), new int[]{R.string.cut, R.string.delete, R.string.clear_selection},
                List.of(() -> { stageMove(selected); files.clearSelection(); },
                        () -> confirmDelete(selected), files::clearSelection));
    }

    private void properties(RemoteStorage.Entry entry) {
        var detail = new ItemProperties(this, entry.name(), entry.directory(), FileTypes.mime(entry.name(), null));
        detail.add(R.string.property_source, serverLabel);
        detail.add(R.string.property_location, "/" + folder);
        if (!entry.directory()) detail.add(R.string.sort_size, ItemProperties.size(this, entry.size()));
        if (entry.modified() > 0) detail.modified(entry.modified());
        detail.dialog().setPositiveButton(R.string.ok, null).show();
    }

    private Download member(RemoteStorage.Entry entry) { return new Download(RemoteStorage.child(folder, entry.name()), entry); }

    private void folderActions() {
        if (busy) return;
        if (move.isEmpty()) menu(getString(R.string.folder_actions), new int[]{R.string.ftps_upload, R.string.create},
                List.of(this::chooseUpload, this::createFolder));
        else menu(getString(R.string.folder_actions), new int[]{R.string.ftps_upload, R.string.create,
                R.string.remote_move_here, R.string.clear_clipboard}, List.of(this::chooseUpload, this::createFolder,
                this::moveHere, () -> { move = List.of(); status.setText(R.string.remote_connected); }));
    }

    private void menu(String title, int[] labels, List<Runnable> commands) {
        UiControls.menu(new CaptureProtection.DialogBuilder(this).setTitle(title), labels,
                (dialog, which) -> commands.get(which).run()).setNegativeButton(R.string.cancel, null).show();
    }

    private void createFolder() {
        String current = folder;
        promptName(R.string.create, "", name -> mutate(() -> remote.mkdir(RemoteStorage.child(current, name))));
    }

    private void promptName(int title, String initial, Consumer<String> confirmed) {
        EditText input = field(R.string.sort_name, initial, InputType.TYPE_CLASS_TEXT);
        input.setSelectAllOnFocus(true);
        AlertDialog dialog = new CaptureProtection.DialogBuilder(this).setTitle(title).setView(input)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString();
            if (!RemoteStorage.validName(name)) { input.setError(getString(R.string.zip_bad_name)); return; }
            dialog.dismiss();
            confirmed.accept(name);
        });
    }

    private void confirmDelete(List<Download> items) {
        new CaptureProtection.DialogBuilder(this).setTitle(R.string.delete).setMessage(getString(R.string.remote_delete_confirm, items.size()))
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.delete, (dialog, which) ->
                        mutate(() -> {
                            for (var item : items) remote.deleteTree(item.path(), item.entry().directory());
                        })).show();
    }

    private void stageMove(List<Download> items) {
        move = List.copyOf(items);
        status.setText(R.string.remote_move_pick_folder);
    }

    private void moveHere() {
        String current = folder;
        List<Download> sources = move;
        runRemote(() -> {
            int moved = 0;
            for (var item : sources) {
                String target = RemoteStorage.child(current, item.entry().name());
                if (item.path().equals(target) || target.startsWith(item.path() + "/")) break;
                try { remote.rename(item.path(), target); }
                catch (IOException failure) { break; }
                moved++;
            }
            return moved;
        }, moved -> {
            move = List.copyOf(sources.subList(moved, sources.size()));
            refreshAfter(moved == sources.size() ? R.string.remote_changed : R.string.remote_partial);
        });
    }

    private interface Mutation { void run() throws IOException; }
    private void mutate(Mutation operation) {
        if (busy) return;
        runRemote(() -> {
            try { operation.run(); return R.string.remote_changed; }
            catch (IOException | RuntimeException failure) { return R.string.remote_partial; }
        }, this::refreshAfter);
    }

    private void refreshAfter(int message) {
        String current = folder;
        runRemote(() -> remote.list(current), listing -> {
            showEntries(listing);
            status.setText(message);
        });
    }

    private void chooseIdentity(Uri uri) {
        identity = uri;
        keyButton.setText(uri == null ? R.string.sftp_choose_identity : R.string.sftp_clear_identity);
        passwordField.setHint(uri == null ? R.string.ftps_password : R.string.sftp_key_passphrase);
        passwordField.setText("");
    }

    private void chooseUpload() {
        uploadFolder = folder;
        if (!pickDocument(UPLOAD, true)) uploadFolder = null;
    }

    private boolean pickDocument(int request, boolean multiple) {
        Intent choose = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(choose, request); return true; }
        catch (RuntimeException unavailable) {
            new CaptureProtection.DialogBuilder(this).setMessage(R.string.error).setPositiveButton(R.string.ok, null).show();
            return false;
        }
    }

    private void save(RemoteStorage.Entry entry) {
        if (pending != null || busy) return;
        pending = new Download(RemoteStorage.child(folder, entry.name()), entry);
        Intent choose = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(FileTypes.mime(entry.name(), null)).putExtra(Intent.EXTRA_TITLE, entry.name());
        try { startActivityForResult(choose, SAVE); }
        catch (RuntimeException unavailable) { pending = null; status.setText(R.string.error); }
    }

    @Override protected void onActivityResult(int request, int outcome, Intent data) {
        super.onActivityResult(request, outcome, data);
        if (request == PRIVATE_KEY) {
            if (outcome == RESULT_OK && data != null && data.getData() != null) chooseIdentity(data.getData());
            return;
        }
        if (request == UPLOAD) {
            String destination = uploadFolder;
            uploadFolder = null;
            if (outcome == RESULT_OK && data != null && destination != null && remote != null) upload(data, destination);
            return;
        }
        if (request != SAVE) return;
        Download download = pending;
        pending = null;
        if (download == null || outcome != RESULT_OK || data == null || data.getData() == null) return;
        Uri target = data.getData();
        TransferProgress progress = new TransferProgress(this, false, 1);
        transfer = progress;
        runRemote(() -> download(download, target, progress), message -> {
            progress.dismiss();
            transfer = null;
            status.setText(message);
        });
    }

    private void upload(Intent data, String destination) {
        var sources = new LinkedHashSet<Uri>();
        if (data.getData() != null) sources.add(data.getData());
        var clips = data.getClipData();
        if (clips != null) {
            if (clips.getItemCount() > RemoteStorage.LIST_LIMIT) { status.setText(R.string.error); return; }
            for (int i = 0; i < clips.getItemCount(); i++) {
                Uri uri = clips.getItemAt(i).getUri();
                if (uri != null) sources.add(uri);
            }
        }
        if (sources.isEmpty()) return;
        TransferProgress progress = new TransferProgress(this, false, sources.size());
        progress.showQueue(sources.stream().map(uri -> java.util.Objects.toString(uri.getLastPathSegment(), "")).toList());
        transfer = progress;
        runRemote(() -> {
            int completed = 0;
            try {
                for (Uri uri : sources) {
                    RemoteStorage.checkCancelled(progress::cancelled);
                    String name;
                    try (var cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                        if (cursor == null || !cursor.moveToFirst()) throw new IOException("Missing upload name");
                        name = cursor.getString(0);
                    }
                    progress.item(completed, name);
                    try (var input = getContentResolver().openInputStream(uri)) {
                        remote.upload(destination, name, input, progress::cancelled, progress::bytes);
                    }
                    completed++;
                }
                return R.string.ftps_uploaded;
            } catch (IOException | RuntimeException failure) { return R.string.remote_partial; }
        }, message -> {
            progress.dismiss();
            transfer = null;
            refreshAfter(message);
        });
    }

    private int download(Download download, Uri target, TransferProgress progress) {
        byte[] buffer = new byte[65536];
        try {
            progress.item(0, download.entry().name());
            long bytes = 0;
            long expected = download.entry().size();
            try (var input = remote.open(download.path()); var output = getContentResolver().openOutputStream(target, "wt")) {
                if (output == null) throw new IOException("Cannot open destination");
                while (true) {
                    DocumentTree.checkCancelled(progress::cancelled);
                    int read = input.read(buffer);
                    if (read == -1) break;
                    DocumentTree.checkCancelled(progress::cancelled);
                    if (expected >= 0 && read > expected - bytes) throw new IOException("Remote file grew");
                    output.write(buffer, 0, read);
                    bytes += read;
                    progress.bytes(bytes);
                }
                if (expected >= 0 && bytes != expected) throw new IOException("Remote file length changed");
            }
            return R.string.ftps_downloaded;
        } catch (Exception failure) {
            try {
                if (DocumentsContract.deleteDocument(getContentResolver(), target)) {
                    return progress.cancelled() ? R.string.remote_download_cancelled : R.string.error;
                }
            } catch (Exception ignored) {}
            return R.string.ftps_download_failed;
        } finally { Arrays.fill(buffer, (byte) 0); }
    }

    private void searchRemote(String query) {
        if (busy) return;
        var cancelled = new AtomicBoolean();
        String base = folder;
        AlertDialog progress = new CaptureProtection.DialogBuilder(this).setTitle(R.string.search_recursive).setMessage(R.string.loading)
                .setNegativeButton(R.string.cancel, (dialog, which) -> cancelled.set(true)).create();
        progress.setOnCancelListener(dialog -> cancelled.set(true));
        progress.show();
        runRemote(() -> {
            try {
                var start = new FolderSearch.Entry<RemoteStorage.Entry>(base, "", true, null);
                return FolderSearch.find(start, query, (node, remaining) -> {
                    var children = remote.list(node.id());
                    int count = Math.min(children.size(), remaining);
                    var found = new ArrayList<FolderSearch.Entry<RemoteStorage.Entry>>(count);
                    for (int i = 0; i < count; i++) {
                        var entry = children.get(i);
                        found.add(new FolderSearch.Entry<>(RemoteStorage.child(node.id(), entry.name()),
                                entry.name(), entry.directory(), entry));
                    }
                    return new FolderSearch.Batch<>(found, count, count != children.size());
                }, () -> { if (cancelled.get() || Thread.currentThread().isInterrupted()) throw new android.os.OperationCanceledException(); });
            } catch (android.os.OperationCanceledException stopped) { return null; }
            finally { runOnUiThread(progress::dismiss); }
        }, result -> {
            status.setText(listingStatus());
            if (result != null && !cancelled.get()) SearchDialogs.showResults(this, result, match -> {
                if (match.entry().directory()) navigate(match.entry().id(), null);
                else navigate(parent(match.entry().id()), match.entry().name());
            });
        });
    }

    private interface Request<T> { T run() throws IOException; }

    private <T> void runRemote(Request<T> request, Consumer<T> result) {
        setBusy(true);
        status.setText(R.string.loading);
        worker.execute(() -> {
            try {
                T value = request.run();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setBusy(false);
                    result.accept(value);
                });
            } catch (IOException | RuntimeException failure) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    tabs.navigationFailed();
                    setBusy(false);
                    status.setText(R.string.ftps_request_failed);
                });
            }
        });
    }

    private void setBusy(boolean busy) {
        this.busy = busy;
        up.setEnabled(!busy && !folder.isEmpty());
        refresh.setEnabled(!busy);
        search.setEnabled(!busy);
        actions.setEnabled(!busy);
        tabs.enableTabs(!busy);
        updateSelection();
    }

    private TextView text(String value) {
        TextView view = new TextView(this);
        view.setPadding(UiControls.dp(this, 8), UiControls.dp(this, 5), UiControls.dp(this, 8), UiControls.dp(this, 5));
        view.setTextColor(palette.foreground());
        view.setText(value);
        return view;
    }

    private EditText field(int label, String value, int type) {
        EditText input = new EditText(this);
        input.setInputType(type);
        input.setSingleLine(true);
        input.setHint(label);
        input.setText(value);
        input.setTextColor(palette.foreground());
        input.setHintTextColor(palette.muted());
        input.setSaveEnabled(false);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        return input;
    }

    private Button icon(String glyph, int title, Runnable action) {
        return UiControls.icon(this, glyph, title, palette.foreground(), android.graphics.Color.TRANSPARENT, action);
    }

    private static void closeAsync(RemoteStorage remote) {
        new Thread(() -> {
            try { remote.close(); } catch (RuntimeException ignored) {}
        }, "remote-storage-close").start();
    }

    @Override public void onBackPressed() {
        if (!busy && !folder.isEmpty()) navigateUp();
        else if (!busy) super.onBackPressed();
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
        worker.shutdownNow();
        if (remote != null) closeAsync(remote);
        if (terminal != null) terminal.close();
        if (ssh != null) closeSsh(ssh);
        super.onDestroy();
    }

    private static void closeSsh(com.jcraft.jsch.Session session) {
        new Thread(session::disconnect, "ssh-close").start();
    }
}
