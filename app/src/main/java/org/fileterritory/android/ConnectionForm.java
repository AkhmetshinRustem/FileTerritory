package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class ConnectionForm {
    private final Activity activity;
    private final String kind;
    private final CheckBox remember;
    private final EditText name;
    private String id;

    ConnectionForm(Activity activity, String kind, LinearLayout form, Appearance.Palette palette, Executor worker,
            BooleanSupplier busy, Consumer<ConnectionProfiles.Profile> fill) {
        this.activity = activity;
        this.kind = kind;
        var profiles = button(activity, palette, R.string.connection_profiles, false, () -> {
            if (busy.getAsBoolean()) return;
            worker.execute(() -> {
                try {
                    var saved = ConnectionProfiles.list(activity, kind);
                    activity.runOnUiThread(() -> {
                        if (!active() || busy.getAsBoolean()) return;
                        if (saved.isEmpty()) { toast(R.string.empty); return; }
                        var rows = new android.widget.ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, saved) {
                            @Override public View getView(int position, View recycled, android.view.ViewGroup parent) {
                                var item = getItem(position);
                                var row = recycled instanceof LinearLayout layout ? layout : profileRow(activity, palette);
                                var card = (LinearLayout) row.getChildAt(0);
                                ((android.widget.TextView) card.getChildAt(0)).setText(item.name());
                                String host = item.host().contains(":") ? "[" + item.host() + "]" : item.host();
                                ((android.widget.TextView) card.getChildAt(1)).setText(android.text.BidiFormatter.getInstance()
                                        .unicodeWrap(item.user() + "@" + host + ":" + item.port(),
                                                android.text.TextDirectionHeuristics.LTR));
                                return row;
                            }
                        };
                        var dialog = new CaptureProtection.DialogBuilder(activity).setTitle(R.string.connection_profiles)
                                .setAdapter(rows, (window, which) -> {
                                    var item = saved.get(which);
                                    load(item);
                                    fill.accept(item);
                                }).setNegativeButton(R.string.cancel, null).create();
                        secure(dialog);
                    });
                } catch (Exception failure) { reportFailure(); }
            });
        });
        add(form, profiles);
        remember = new CheckBox(activity);
        remember.setText(R.string.connection_save);
        remember.setTextColor(palette.foreground());
        remember.setMinHeight(UiControls.dp(activity, 48));
        remember.setSaveEnabled(false);
        form.addView(remember);
        name = new EditText(activity);
        name.setHint(R.string.sort_name);
        name.setTextColor(palette.foreground());
        name.setHintTextColor(palette.muted());
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT);
        name.setSaveEnabled(false);
        name.setVisibility(View.GONE);
        form.addView(name);
        var forget = button(activity, palette, R.string.delete, false, () -> {
            if (busy.getAsBoolean() || id == null) return;
            String selected = id;
            var dialog = new CaptureProtection.DialogBuilder(activity).setTitle(R.string.connection_profiles)
                    .setMessage(R.string.delete_confirm).setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete, (window, which) -> worker.execute(() -> {
                        try {
                            ConnectionProfiles.update(activity, selected, null);
                            activity.runOnUiThread(() -> {
                                if (active() && selected.equals(id)) {
                                    id = null;
                                    name.setText("");
                                    remember.setChecked(false);
                                }
                            });
                        } catch (Exception failure) { reportFailure(); }
                    })).create();
            secure(dialog);
        });
        add(form, forget);
        forget.setVisibility(View.GONE);
        remember.setOnCheckedChangeListener((view, checked) -> {
            name.setVisibility(checked ? View.VISIBLE : View.GONE);
            forget.setVisibility(checked && id != null ? View.VISIBLE : View.GONE);
        });
    }

    private static LinearLayout profileRow(Activity activity, Appearance.Palette palette) {
        var row = new LinearLayout(activity);
        int inset = UiControls.dp(activity, 12);
        int gap = UiControls.dp(activity, 4);
        row.setPaddingRelative(inset, gap, inset, gap);
        var card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPaddingRelative(inset, inset, inset, inset);
        card.setBackground(Appearance.card(activity, palette, Appearance.effects(activity)));
        var title = new android.widget.TextView(activity);
        title.setTextSize(17);
        title.setTextColor(palette.foreground());
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        card.addView(title);
        var address = new android.widget.TextView(activity);
        address.setTextSize(14);
        address.setTextColor(palette.muted());
        address.setPaddingRelative(0, gap, 0, 0);
        card.addView(address);
        row.addView(card, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private void load(ConnectionProfiles.Profile item) {
        id = item.id();
        name.setText(item.name());
        if (remember.isChecked()) remember.setChecked(false);
        remember.setChecked(true);
    }

    ConnectionProfiles.Profile snapshot(String host, int port, String user, String endpoint, String domain,
            int mode, char[] password, String identity) {
        if (!remember.isChecked()) return null;
        String label = name.getText().toString().strip();
        return new ConnectionProfiles.Profile(id == null ? UUID.randomUUID().toString() : id, kind,
                label.isBlank() ? host : label, host, port, user, endpoint, domain, mode, new String(password), identity);
    }

    void save(ConnectionProfiles.Profile profile) {
        if (profile == null) return;
        try {
            if (!profile.identity().isEmpty()) {
                activity.getContentResolver().takePersistableUriPermission(android.net.Uri.parse(profile.identity()),
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            ConnectionProfiles.update(activity, profile.id(), profile);
        } catch (Exception failure) { reportFailure(); }
    }

    private boolean active() { return !activity.isFinishing() && !activity.isDestroyed(); }

    private void reportFailure() { activity.runOnUiThread(() -> { if (active()) toast(R.string.error); }); }
    private void toast(int message) { android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_SHORT).show(); }

    private static void secure(AlertDialog dialog) {
        dialog.show();
    }

    static Button button(Activity activity, Appearance.Palette palette, int label, boolean primary, Runnable action) {
        int ink = primary ? (palette.light() ? Color.WHITE : Color.BLACK) : palette.foreground();
        return UiControls.text(activity, activity.getText(label), ink,
                primary ? palette.accent() : palette.tile(), primary ? ink : palette.accent(), action);
    }

    static void add(LinearLayout form, Button button) {
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.topMargin = UiControls.dp(form.getContext(), 8);
        form.addView(button, slot);
    }
}
