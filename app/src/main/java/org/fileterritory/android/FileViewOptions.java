package org.fileterritory.android;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.function.IntConsumer;

/** Shared sorting and display controls for file listings. */
final class FileViewOptions {
    static final int[] SORT_FIELDS = {R.string.sort_name, R.string.sort_size, R.string.sort_date, R.string.sort_type};
    private static final int[] DIRECTIONS = {R.string.ascending, R.string.descending};
    private static final int[] MODES = {R.string.view_auto, R.string.view_list, R.string.view_grid};
    private static final int[] MODE_ICONS = {R.drawable.ic_ui_display_auto, R.drawable.ic_ui_list, R.drawable.ic_ui_grid};
    private static final int MAX_COLUMNS = 6;

    static void sort(Context context, Appearance.Palette palette, boolean secure, int[] fields,
            int field, boolean descending, IntConsumer apply) {
        LinearLayout content = content(context);
        RadioGroup criteria = choices(context, palette, fields, field, null);
        RadioGroup order = choices(context, palette, DIRECTIONS, descending ? 1 : 0, null);
        content.addView(criteria);
        View divider = new View(context);
        divider.setBackgroundColor((palette.muted() & 0xffffff) | 0x40000000);
        var line = new LinearLayout.LayoutParams(-1, UiControls.dp(context, 1));
        line.setMargins(0, UiControls.dp(context, 7), 0, UiControls.dp(context, 7));
        content.addView(divider, line);
        content.addView(order);
        show(context, secure, R.string.sort, content,
                () -> apply.accept(selectedIndex(criteria) * 2 + selectedIndex(order)));
    }

    private static final int[] FILTERS = {R.string.filter_all, R.string.filter_folders, R.string.filter_images,
            R.string.filter_video, R.string.filter_audio, R.string.filter_other};

    static void filter(Context context, Appearance.Palette palette, boolean secure, int current, IntConsumer apply) {
        choose(context, palette, secure, R.string.filter_label, FILTERS, current, apply);
    }

    static void fileFilter(Context context, Appearance.Palette palette, boolean secure, int current, IntConsumer apply) {
        int[] labels = {FILTERS[0], FILTERS[2], FILTERS[3], FILTERS[4], FILTERS[5]};
        choose(context, palette, secure, R.string.filter_label, labels, current == 0 ? 0 : current - 1,
                selected -> apply.accept(selected == 0 ? 0 : selected + 1));
    }

    static void choose(Context context, Appearance.Palette palette, boolean secure, int title,
            int[] labels, int current, IntConsumer apply) {
        LinearLayout content = content(context);
        RadioGroup options = choices(context, palette, labels, current, null);
        content.addView(options);
        show(context, secure, title, content, () -> apply.accept(selectedIndex(options)));
    }

    static void filterState(android.widget.Button button, int value, Appearance.Palette palette) {
        button.setStateDescription(button.getContext().getString(FILTERS[value]));
        UiControls.setIcon(button, "≡", value == 0 ? palette.foreground() : palette.accent());
    }

    static int filterLabel(int value) { return FILTERS[value]; }

    static boolean matches(int filter, boolean directory, String mime) {
        if (filter == 0) return true;
        if (directory) return filter == 1;
        String type = mime == null ? "" : mime;
        return switch (filter) {
            case 2 -> type.startsWith("image/");
            case 3 -> type.startsWith("video/");
            case 4 -> type.startsWith("audio/");
            case 5 -> !type.startsWith("image/") && !type.startsWith("video/") && !type.startsWith("audio/");
            default -> false;
        };
    }

    static void display(Context context, Appearance.Palette palette, boolean secure, int mode, IntConsumer apply) {
        var prefs = context.getSharedPreferences("settings", 0);
        LinearLayout content = content(context);
        RadioGroup modes = choices(context, palette, MODES, mode, MODE_ICONS);
        content.addView(modes);

        TextView label = new TextView(context);
        label.setText(R.string.settings_grid_columns);
        label.setTextColor(palette.foreground());
        label.setTextSize(14);
        label.setPaddingRelative(UiControls.dp(context, 12), UiControls.dp(context, 12), 0, 0);
        content.addView(label);

        Spinner columns = new Spinner(context, Spinner.MODE_DROPDOWN);
        columns.setId(View.generateViewId());
        columns.setMinimumHeight(UiControls.dp(context, 48));
        label.setLabelFor(columns.getId());
        String[] labels = new String[MAX_COLUMNS + 1];
        for (int count = 0; count < labels.length; count++) labels[count] = columnsLabel(context, count);
        var adapter = new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        columns.setAdapter(adapter);
        columns.setSelection(Math.max(0, Math.min(MAX_COLUMNS, prefs.getInt(AdaptiveFileGrid.COLUMN_SETTING, 0))));
        content.addView(columns, new LinearLayout.LayoutParams(-1, -2));
        show(context, secure, R.string.view_mode, content, () -> {
            prefs.edit().putInt(AdaptiveFileGrid.COLUMN_SETTING, columns.getSelectedItemPosition()).apply();
            apply.accept(selectedIndex(modes));
        });
    }

    static String columnsLabel(Context context, int columns) {
        return columns <= 0 ? context.getString(R.string.view_auto)
                : context.getResources().getQuantityString(R.plurals.grid_up_to_columns, columns, columns);
    }

    private static LinearLayout content(Context context) {
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        int inset = UiControls.dp(context, 16);
        content.setPaddingRelative(inset, UiControls.dp(context, 8), inset, UiControls.dp(context, 4));
        return content;
    }

    private static RadioGroup choices(Context context, Appearance.Palette palette, int[] labels,
            int current, int[] icons) {
        RadioGroup group = new RadioGroup(context);
        group.setOrientation(RadioGroup.VERTICAL);
        int pad = UiControls.dp(context, 12);
        int margin = UiControls.dp(context, 3);
        int size = UiControls.dp(context, 22);
        int[] checked = {android.R.attr.state_checked};
        int[][] states = {checked, {}};
        var tint = new ColorStateList(states, new int[]{palette.accent(), palette.muted()});
        for (int i = 0; i < labels.length; i++) {
            RadioButton option = new RadioButton(context);
            option.setId(View.generateViewId());
            option.setText(labels[i]);
            option.setTextColor(palette.foreground());
            option.setTextSize(16);
            option.setMinHeight(UiControls.dp(context, 48));
            option.setPaddingRelative(pad, margin, pad, margin);
            option.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            option.setButtonTintList(tint);
            if (icons != null) {
                var icon = context.getDrawable(icons[i]).mutate();
                icon.setTintList(tint);
                icon.setBounds(0, 0, size, size);
                option.setCompoundDrawablesRelative(null, null, icon, null);
                option.setCompoundDrawablePadding(pad);
            }
            GradientDrawable shape = new GradientDrawable();
            shape.setCornerRadius(UiControls.dp(context, 12));
            int highlight = (palette.accent() & 0xffffff) | (palette.light() ? 0x1a000000 : 0x28000000);
            shape.setColor(new ColorStateList(states, new int[]{highlight, palette.tile()}));
            option.setBackground(UiControls.ripple(context, shape, palette.accent()));
            var row = new RadioGroup.LayoutParams(-1, -2);
            row.bottomMargin = margin;
            group.addView(option, row);
        }
        group.check(group.getChildAt(Math.max(0, Math.min(current, labels.length - 1))).getId());
        return group;
    }

    private static int selectedIndex(RadioGroup choices) {
        return choices.indexOfChild(choices.findViewById(choices.getCheckedRadioButtonId()));
    }

    private static void show(Context context, boolean secure, int title, LinearLayout content, Runnable apply) {
        ScrollView scroll = new ScrollView(context);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        AlertDialog dialog = new CaptureProtection.DialogBuilder(context).setTitle(title).setView(scroll)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, (ignored, which) -> apply.run())
                .create();
        dialog.show();
    }

    private FileViewOptions() {}
}
