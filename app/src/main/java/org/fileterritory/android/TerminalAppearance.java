package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.widget.EditText;

final class TerminalAppearance {
    static final String BACKGROUND = "ssh_terminal_background", FOREGROUND = "ssh_terminal_foreground";
    static final String SIZE = "ssh_terminal_size", FONT = "ssh_terminal_font";
    static final int DEFAULT_BACKGROUND = 0xff10181d, DEFAULT_FOREGROUND = 0xffe4eceb;
    static final String[] FONTS = {"monospace", "sans-serif", "serif"};
    static final int[] FONT_LABELS = {R.string.ssh_font_mono, R.string.ssh_font_sans, R.string.ssh_font_serif};
    static final int[] SIZES = {10, 12, 14, 16, 18, 20, 24};

    static int color(Activity activity, boolean background) {
        return Appearance.settings(activity).getInt(background ? BACKGROUND : FOREGROUND,
                background ? DEFAULT_BACKGROUND : DEFAULT_FOREGROUND);
    }

    static String hex(int color) { return String.format(java.util.Locale.ROOT, "#%06X", color & 0xffffff); }
    static int size(Activity activity) { return Math.max(10, Math.min(24, Appearance.settings(activity).getInt(SIZE, 14))); }
    static int font(Activity activity) { return Math.max(0, Math.min(FONTS.length - 1, Appearance.settings(activity).getInt(FONT, 0))); }
    static Typeface typeface(Activity activity) { return Typeface.create(FONTS[font(activity)], Typeface.NORMAL); }

    static void chooseColor(Activity owner, boolean background, Runnable updated) {
        String key = background ? BACKGROUND : FOREGROUND;
        var field = new EditText(owner);
        field.setSingleLine();
        field.setText(hex(color(owner, background)));
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setSelectAllOnFocus(true);
        var box = new android.widget.FrameLayout(owner);
        int padding = UiControls.dp(owner, 20);
        box.setPadding(padding, 0, padding, 0);
        box.addView(field);
        var dialog = new CaptureProtection.DialogBuilder(owner).setTitle(background ? R.string.ssh_background : R.string.ssh_foreground)
                .setView(box).setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String text = field.getText().toString().trim();
            if (!text.matches("#?[0-9A-Fa-f]{6}")) { field.setError(owner.getString(R.string.ssh_color_hint)); return; }
            int color = Color.parseColor(text.startsWith("#") ? text : "#" + text);
            Appearance.settings(owner).edit().putInt(key, color).apply();
            dialog.dismiss();
            updated.run();
        });
    }

    static void chooseFont(Activity owner, Runnable updated) {
        String[] labels = java.util.Arrays.stream(FONT_LABELS).mapToObj(owner::getString).toArray(String[]::new);
        new CaptureProtection.DialogBuilder(owner).setTitle(R.string.ssh_font).setSingleChoiceItems(labels, font(owner), (dialog, item) -> {
            Appearance.settings(owner).edit().putInt(FONT, item).apply();
            dialog.dismiss();
            updated.run();
        }).setNegativeButton(R.string.cancel, null).show();
    }

    static void chooseSize(Activity owner, Runnable updated) {
        var labels = java.util.Arrays.stream(SIZES).mapToObj(value -> owner.getString(R.string.ssh_font_sp, value)).toArray(String[]::new);
        int position = java.util.Arrays.binarySearch(SIZES, size(owner));
        new CaptureProtection.DialogBuilder(owner).setTitle(R.string.ssh_font_size).setSingleChoiceItems(labels, position, (dialog, item) -> {
            Appearance.settings(owner).edit().putInt(SIZE, SIZES[item]).apply();
            dialog.dismiss();
            updated.run();
        }).setNegativeButton(R.string.cancel, null).show();
    }

    private TerminalAppearance() {}
}
