package org.fileterritory.android;

import android.app.Activity;
import android.os.CancellationSignal;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.NumberFormat;
import java.util.concurrent.Executor;

final class PrivacyAudit {
    record Memory(int clipboard, int listing, int tabs, long thumbnails, int remote, int containers) {}
    private record Footprint(long bytes, int files, boolean partial) {
        String label(Activity activity, NumberFormat numbers) {
            String value = android.text.format.Formatter.formatFileSize(activity, bytes) + " · " + numbers.format(files);
            return partial ? activity.getString(R.string.size_partial, value) : value;
        }
    }

    static void show(Activity activity, Executor worker, boolean systemFirst, java.util.function.Supplier<Memory> snapshot,
            Runnable clearCopy, Runnable clearThumbnails) {
        var palette = Appearance.palette(activity);
        var numbers = NumberFormat.getIntegerInstance(activity.getResources().getConfiguration().getLocales().get(0));
        var dialog = MediaStage.privateDialog(activity);
        var root = column(activity);
        Appearance.backdrop(root, palette, Appearance.effects(activity));
        var toolbar = new LinearLayout(activity);
        toolbar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        toolbar.addView(UiControls.icon(activity, "←", R.string.back, palette.foreground(),
                android.graphics.Color.TRANSPARENT, dialog::dismiss));
        var title = text(activity, activity.getText(R.string.privacy_audit), 21, palette.foreground());
        title.setAccessibilityHeading(true);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        var refresh = UiControls.icon(activity, "↻", R.string.refresh, palette.foreground(),
                android.graphics.Color.TRANSPARENT, () -> {});
        toolbar.addView(refresh);
        root.addView(toolbar);
        var sections = new LinearLayout(activity);
        sections.setPaddingRelative(UiControls.dp(activity, 16), UiControls.dp(activity, 4),
                UiControls.dp(activity, 16), UiControls.dp(activity, 8));
        sections.setBaselineAligned(false);
        root.addView(sections);

        var own = column(activity);
        var system = column(activity);
        ScrollView ownScroll = page(activity, own);
        ScrollView systemScroll = page(activity, system);
        var pages = new android.widget.FrameLayout(activity);
        pages.addView(ownScroll, new android.widget.FrameLayout.LayoutParams(-1, -1));
        pages.addView(systemScroll, new android.widget.FrameLayout.LayoutParams(-1, -1));
        root.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));

        var ownTab = UiControls.text(activity, activity.getText(R.string.settings_application), palette.foreground(),
                palette.tile(), palette.accent(), () -> {});
        var systemTab = UiControls.text(activity, activity.getText(R.string.privacy_system_tab), palette.foreground(),
                palette.tile(), palette.accent(), () -> {});
        ownTab.setOnClickListener(view -> switchSection(ownScroll, systemScroll, ownTab, systemTab, palette));
        systemTab.setOnClickListener(view -> switchSection(systemScroll, ownScroll, systemTab, ownTab, palette));
        var first = new LinearLayout.LayoutParams(0, -1, 1);
        first.setMarginEnd(UiControls.dp(activity, 6));
        sections.addView(ownTab, first);
        sections.addView(systemTab, new LinearLayout.LayoutParams(0, -1, 1));
        if (systemFirst) switchSection(systemScroll, ownScroll, systemTab, ownTab, palette);
        else switchSection(ownScroll, systemScroll, ownTab, systemTab, palette);

        var signal = new CancellationSignal();
        dialog.setContentView(root);
        dialog.setOnDismissListener(window -> signal.cancel());
        Runnable reload = () -> {
            refresh.setEnabled(false);
            system.removeAllViews();
            showSystem(activity, system, palette);
            reloadApp(activity, worker, own, palette, numbers, snapshot, clearCopy, clearThumbnails, signal,
                    () -> refresh.setEnabled(true));
        };
        refresh.setOnClickListener(view -> reload.run());
        dialog.show();
        dialog.getWindow().setLayout(-1, -1);
        reload.run();
    }

    private static void reloadApp(Activity activity, Executor worker, LinearLayout own, Appearance.Palette palette,
            NumberFormat numbers, java.util.function.Supplier<Memory> snapshot, Runnable clearCopy,
            Runnable clearThumbnails, CancellationSignal signal, Runnable ready) {
        own.removeAllViews();
        Memory memory = snapshot.get();
        var storage = group(own, palette, R.string.storage);
        var status = text(activity, activity.getText(R.string.loading), 14, palette.muted());
        storage.addView(status);
        var access = group(own, palette, R.string.property_access);
        int grantCount = activity.getContentResolver().getPersistedUriPermissions().size();
        var grants = add(access, palette, R.string.audit_grants, numbers.format(grantCount));
        if (grantCount > 0) action(access, palette, R.string.audit_grants, () -> manageGrants(activity, () -> grants.setText(
                numbers.format(activity.getContentResolver().getPersistedUriPermissions().size()))));

        var session = group(own, palette, R.string.privacy_session);
        var clipboard = add(session, palette, R.string.audit_clipboard, numbers.format(memory.clipboard()));
        if (memory.clipboard() > 0) action(session, palette, R.string.clear_clipboard,
                () -> confirm(activity, R.string.audit_clipboard, () -> {
                    clearCopy.run();
                    clipboard.setText(numbers.format(snapshot.get().clipboard()));
                }));
        var thumbnails = add(session, palette, R.string.privacy_thumbnails,
                android.text.format.Formatter.formatFileSize(activity, memory.thumbnails()));
        if (memory.thumbnails() > 0) action(session, palette, R.string.delete,
                () -> confirm(activity, R.string.privacy_thumbnails, () -> {
                    clearThumbnails.run();
                    thumbnails.setText(android.text.format.Formatter.formatFileSize(activity, snapshot.get().thumbnails()));
                }));
        add(session, palette, R.string.audit_tabs, numbers.format(memory.tabs()));
        add(session, palette, R.string.audit_remotes, numbers.format(memory.remote()));
        add(session, palette, R.string.audit_containers, numbers.format(memory.containers()));
        add(session, palette, R.string.audit_listing, numbers.format(memory.listing()));
        var runtime = Runtime.getRuntime();
        add(session, palette, R.string.privacy_memory,
                android.text.format.Formatter.formatFileSize(activity, runtime.totalMemory() - runtime.freeMemory()));
        own.addView(text(activity, activity.getText(R.string.privacy_audit_scope), 13, palette.muted()));

        worker.execute(() -> {
            try {
                var cache = footprint(activity.getCacheDir().toPath(), signal);
                var files = footprint(activity.getFilesDir().toPath(), signal);
                var preferences = footprint(Path.of(activity.getApplicationInfo().dataDir, "shared_prefs"), signal);
                var profiles = footprint(activity.getNoBackupFilesDir().toPath().resolve(ConnectionProfiles.FILE_NAME), signal);
                activity.runOnUiThread(() -> {
                    if (signal.isCanceled() || activity.isDestroyed()) return;
                    storage.removeView(status);
                    var cacheBytes = add(storage, palette, R.string.privacy_cache, cache.label(activity, numbers));
                    if (cache.files() > 0) action(storage, palette, R.string.privacy_cache, () -> manageCache(activity, worker, () ->
                            worker.execute(() -> {
                                var current = footprint(activity.getCacheDir().toPath(), new CancellationSignal());
                                activity.runOnUiThread(() -> { if (!signal.isCanceled()) cacheBytes.setText(current.label(activity, numbers)); });
                            })));
                    add(storage, palette, R.string.privacy_private_files, files.label(activity, numbers));
                    add(storage, palette, R.string.settings, preferences.label(activity, numbers));
                    var profileBytes = add(storage, palette, R.string.connection_profiles, profiles.label(activity, numbers));
                    if (profiles.files() > 0) action(storage, palette, R.string.connection_profiles, () -> manageProfiles(activity, worker, () ->
                            worker.execute(() -> {
                                var current = footprint(activity.getNoBackupFilesDir().toPath().resolve(
                                        ConnectionProfiles.FILE_NAME), new CancellationSignal());
                                activity.runOnUiThread(() -> { if (!signal.isCanceled()) profileBytes.setText(current.label(activity, numbers)); });
                            })));
                    ready.run();
                });
            } catch (android.os.OperationCanceledException stopped) { /* Dialog dismissed. */ }
        });
    }

    private static void switchSection(android.view.View next, android.view.View previous,
            android.widget.Button selected, android.widget.Button other, Appearance.Palette palette) {
        next.setVisibility(android.view.View.VISIBLE);
        previous.setVisibility(android.view.View.GONE);
        styleTab(selected, true, palette);
        styleTab(other, false, palette);
    }

    private static void styleTab(android.widget.Button button, boolean selected, Appearance.Palette palette) {
        button.setSelected(selected);
        button.setTextColor(selected ? palette.accent() : palette.foreground());
        button.setBackground(UiControls.background(button.getContext(),
                selected ? palette.tile() : palette.panel(), palette.accent()));
    }

    private static void showSystem(Activity activity, LinearLayout section, Appearance.Palette palette) {
        var access = group(section, palette, R.string.privacy_accessibility);
        var manager = activity.getSystemService(android.view.accessibility.AccessibilityManager.class);
        var services = manager == null ? java.util.List.<android.accessibilityservice.AccessibilityServiceInfo>of()
                : manager.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
        if (services.isEmpty()) access.addView(text(activity, activity.getText(R.string.no_items), 15, palette.muted()));
        for (var service : services) {
            var info = service.getResolveInfo();
            if (info == null || info.serviceInfo == null) continue;
            var serviceName = info.loadLabel(activity.getPackageManager());
            var packageName = info.serviceInfo.packageName;
            var button = UiControls.text(activity, serviceName, palette.foreground(), palette.tile(), palette.accent(), () ->
                    new CaptureProtection.DialogBuilder(activity).setTitle(serviceName).setMessage(packageName)
                            .setPositiveButton(R.string.close, null).show());
            button.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
            var slot = new LinearLayout.LayoutParams(-1, -2);
            slot.bottomMargin = UiControls.dp(activity, 5);
            access.addView(button, slot);
        }
        action(access, palette, R.string.settings, () ->
                systemSettings(activity, android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
        var signals = group(section, palette, R.string.privacy_system_tab);
        int adb = android.provider.Settings.Global.getInt(activity.getContentResolver(),
                android.provider.Settings.Global.ADB_ENABLED, -1);
        add(signals, palette, R.string.privacy_adb, activity.getString(adb < 0 ? R.string.property_unavailable
                : adb == 1 ? R.string.privacy_enabled : R.string.privacy_disabled));
        action(signals, palette, R.string.privacy_app_settings, () ->
                systemSettings(activity, android.provider.Settings.ACTION_APPLICATION_SETTINGS));
        section.addView(text(activity, activity.getText(R.string.privacy_system_scope), 13, palette.muted()));
    }
    private static void systemSettings(Activity activity, String action) {
        try { activity.startActivity(new android.content.Intent(action)); }
        catch (android.content.ActivityNotFoundException unavailable) { error(activity); }
    }

    private static void manageCache(Activity activity, Executor worker, Runnable changed) {
        worker.execute(() -> {
            var base = activity.getCacheDir().toPath();
            long cutoff = System.currentTimeMillis() - java.util.concurrent.TimeUnit.DAYS.toMillis(1);
            try (var walk = Files.walk(base, 12)) {
                var files = walk.limit(20_000).filter(file -> stale(file, cutoff)).limit(100).toList();
                String[] names = files.stream().map(file -> {
                    String path = base.relativize(file).toString();
                    try {
                        return path + "\n" + android.text.format.Formatter.formatFileSize(activity, Files.size(file))
                                + " · " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                                java.text.DateFormat.SHORT).format(new java.util.Date(Files.getLastModifiedTime(file).toMillis()));
                    } catch (IOException ignored) { return path; }
                }).toArray(String[]::new);
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed() || activity.isFinishing()) { return; }
                    if (files.isEmpty()) {
                        android.widget.Toast.makeText(activity, R.string.no_matches, android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    UiControls.menu(new CaptureProtection.DialogBuilder(activity).setTitle(R.string.privacy_cache),
                            names, (dialog, index) -> confirm(activity, R.string.privacy_cache, () -> worker.execute(() -> {
                                var file = files.get(index);
                                try {
                                    var root = base.toRealPath();
                                    if (file.toRealPath().startsWith(root) && stale(file, cutoff)) {
                                        Files.delete(file);
                                        changed.run();
                                    }
                                } catch (IOException | SecurityException failure) { activity.runOnUiThread(() -> error(activity)); }
                            }))).setNegativeButton(R.string.close, null).show();
                });
            } catch (IOException | RuntimeException unavailable) { activity.runOnUiThread(() -> error(activity)); }
        });
    }

    private static boolean stale(Path file, long cutoff) {
        try {
            var attrs = Files.readAttributes(file, BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            return attrs.isRegularFile() && attrs.lastModifiedTime().toMillis() < cutoff;
        } catch (IOException | SecurityException failure) { return false; }
    }

    private static void manageGrants(Activity activity, Runnable changed) {
        var resolver = activity.getContentResolver();
        var entries = resolver.getPersistedUriPermissions();
        if (entries.isEmpty()) return;
        String[] names = entries.stream().map(grant -> grant.getUri().toString()).toArray(String[]::new);
        UiControls.menu(new CaptureProtection.DialogBuilder(activity).setTitle(R.string.audit_grants), names, (dialog, index) -> {
            var grant = entries.get(index);
            confirm(activity, R.string.audit_grants, R.string.privacy_grant_consequence, () -> {
                int flags = (grant.isReadPermission() ? android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                        | (grant.isWritePermission() ? android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
                try { resolver.releasePersistableUriPermission(grant.getUri(), flags); changed.run(); }
                catch (SecurityException failure) { error(activity); }
            });
        }).setNegativeButton(R.string.close, null).show();
    }

    private static void manageProfiles(Activity activity, Executor worker, Runnable changed) {
        worker.execute(() -> {
            try {
                var profiles = ConnectionProfiles.list(activity, null);
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed() || activity.isFinishing() || profiles.isEmpty()) return;
                    String[] names = profiles.stream().map(item -> item.name() + " · " + item.kind() + " · " + item.host())
                            .toArray(String[]::new);
                    UiControls.menu(new CaptureProtection.DialogBuilder(activity).setTitle(R.string.connection_profiles),
                            names, (dialog, index) -> confirm(activity, R.string.connection_profiles,
                                    R.string.privacy_profile_consequence, () -> worker.execute(() -> {
                                try {
                                    ConnectionProfiles.update(activity, profiles.get(index).id(), null);
                                    changed.run();
                                } catch (Exception failure) { activity.runOnUiThread(() -> error(activity)); }
                            }))).setNegativeButton(R.string.close, null).show();
                });
            } catch (Exception failure) { activity.runOnUiThread(() -> error(activity)); }
        });
    }

    private static void confirm(Activity activity, int title, Runnable action) {
        confirm(activity, title, R.string.delete_confirm, action);
    }

    private static void confirm(Activity activity, int title, int message, Runnable action) {
        new CaptureProtection.DialogBuilder(activity).setTitle(title).setMessage(message)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.delete, (dialog, which) -> action.run()).show();
    }

    private static void error(Activity activity) {
        if (!activity.isDestroyed() && !activity.isFinishing()) {
            android.widget.Toast.makeText(activity, R.string.error, android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private static void action(LinearLayout rows, Appearance.Palette palette, int title, Runnable click) {
        var context = rows.getContext();
        var button = UiControls.text(context, context.getText(title), palette.foreground(), palette.tile(), palette.accent(), click);
        rows.addView(button, new LinearLayout.LayoutParams(-1, -2));
    }

    private static Footprint footprint(Path path, CancellationSignal signal) {
        long[] bytes = {0};
        int[] files = {0};
        int[] visited = {0};
        boolean[] partial = {false};
        try {
            if (Files.notExists(path)) return new Footprint(0, 0, false);
            Files.walkFileTree(path, new SimpleFileVisitor<>() {
                private FileVisitResult check() {
                    signal.throwIfCanceled();
                    if (++visited[0] <= 20_000) return FileVisitResult.CONTINUE;
                    partial[0] = true;
                    return FileVisitResult.TERMINATE;
                }
                @Override public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attrs) { return check(); }
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    var next = check();
                    if (next == FileVisitResult.CONTINUE && attrs.isRegularFile()) {
                        bytes[0] += Math.min(attrs.size(), Long.MAX_VALUE - bytes[0]);
                        files[0]++;
                    }
                    return next;
                }
                @Override public FileVisitResult visitFileFailed(Path file, IOException failure) {
                    partial[0] = true;
                    return check();
                }
            });
        } catch (IOException | SecurityException unavailable) { partial[0] = true; }
        return new Footprint(bytes[0], files[0], partial[0]);
    }

    private static LinearLayout column(Activity activity) {
        var view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private static ScrollView page(Activity activity, LinearLayout content) {
        var scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        var wrapper = new LinearLayout(activity);
        wrapper.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        int inset = UiControls.dp(activity, 16);
        content.setPaddingRelative(inset, 0, inset, inset);
        var bounded = UiControls.column(activity, 640);
        bounded.setOrientation(LinearLayout.VERTICAL);
        bounded.addView(content, new LinearLayout.LayoutParams(-1, -2));
        wrapper.addView(bounded, new LinearLayout.LayoutParams(-1, -2));
        scroll.addView(wrapper);
        return scroll;
    }

    private static TextView text(android.content.Context context, CharSequence value, int size, int color) {
        var text = new TextView(context);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        return text;
    }

    private static LinearLayout group(LinearLayout parent, Appearance.Palette palette, int label) {
        var context = parent.getContext();
        var card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        int inset = UiControls.dp(context, 14);
        card.setPaddingRelative(inset, inset, inset, inset);
        card.setBackground(Appearance.card(context, palette, Appearance.effects(context)));
        var title = text(context, context.getText(label), 18, palette.foreground());
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setAccessibilityHeading(true);
        card.addView(title);
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.bottomMargin = UiControls.dp(context, 10);
        parent.addView(card, slot);
        return card;
    }

    private static TextView add(LinearLayout group, Appearance.Palette palette, int title, String value) {
        var context = group.getContext();
        var row = new LinearLayout(context);
        boolean stacked = context.getResources().getConfiguration().fontScale > 1.3f;
        row.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setScreenReaderFocusable(true);
        int inset = UiControls.dp(context, 6);
        row.setPaddingRelative(0, inset, 0, inset);
        var label = text(context, context.getText(title), 14, palette.muted());
        var summary = text(context, value, 15, palette.foreground());
        summary.setTypeface(null, android.graphics.Typeface.BOLD);
        if (stacked) {
            row.addView(label);
            row.addView(summary);
        } else {
            var weights = new LinearLayout.LayoutParams(0, -2, 3);
            weights.setMarginEnd(UiControls.dp(context, 10));
            row.addView(label, weights);
            summary.setGravity(android.view.Gravity.END);
            row.addView(summary, new LinearLayout.LayoutParams(0, -2, 2));
        }
        group.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return summary;
    }
    private PrivacyAudit() {}
}
