package org.fileterritory.android;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.widget.Button;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.view.View;
import android.view.ViewGroup;
import java.util.Map;

final class UiControls {
    private static final Map<Integer, Integer> MENU_ICONS = Map.ofEntries(
            Map.entry(R.string.properties, R.drawable.ic_ui_info), Map.entry(R.string.checksum, R.drawable.ic_ui_info),
            Map.entry(R.string.rename, R.drawable.ic_ui_rename), Map.entry(R.string.delete, R.drawable.ic_ui_delete),
            Map.entry(R.string.share_item, R.drawable.ic_ui_share), Map.entry(R.string.ftps_download, R.drawable.ic_ui_download),
            Map.entry(R.string.zip_extract, R.drawable.ic_ui_download), Map.entry(R.string.archive_extract_selected, R.drawable.ic_ui_download),
            Map.entry(R.string.create, R.drawable.ic_ui_add), Map.entry(R.string.create_menu, R.drawable.ic_ui_add),
            Map.entry(R.string.create_file, R.drawable.ic_ui_add), Map.entry(R.string.new_tab, R.drawable.ic_ui_add),
            Map.entry(R.string.duplicate_item, R.drawable.ic_ui_copy), Map.entry(R.string.cut, R.drawable.ic_ui_cut),
            Map.entry(R.string.remote_move_here, R.drawable.ic_ui_paste), Map.entry(R.string.archive_create, R.drawable.ic_ui_archive),
            Map.entry(R.string.archive_volumes, R.drawable.ic_ui_archive), Map.entry(R.string.gzip_compress, R.drawable.ic_ui_archive),
            Map.entry(R.string.close, R.drawable.ic_ui_close), Map.entry(R.string.sort, R.drawable.ic_ui_sort),
            Map.entry(R.string.convert_action, R.drawable.ic_ui_convert),
            Map.entry(R.string.add_favorite, R.drawable.ic_ui_favorites), Map.entry(R.string.back, R.drawable.ic_ui_up),
            Map.entry(R.string.folder_actions, R.drawable.ic_ui_more), Map.entry(R.string.clear_selection, R.drawable.ic_ui_deselect_all),
            Map.entry(R.string.select_visible, R.drawable.ic_ui_select_all), Map.entry(R.string.select_action, R.drawable.ic_ui_select_all),
            Map.entry(R.string.exit_selection, R.drawable.ic_ui_deselect_all), Map.entry(R.string.paste_action, R.drawable.ic_ui_paste),
            Map.entry(R.string.open_external, R.drawable.ic_ui_external), Map.entry(R.string.association_title, R.drawable.ic_ui_settings),
            Map.entry(R.string.editor_open_code, R.drawable.ic_ui_terminal), Map.entry(R.string.ssh_terminal, R.drawable.ic_ui_terminal),
            Map.entry(R.string.ftps_open_folder, R.drawable.ic_ui_folder), Map.entry(R.string.ftps_upload, R.drawable.ic_ui_up),
            Map.entry(R.string.archive_extract_folder, R.drawable.ic_ui_download), Map.entry(R.string.zip_extract_all, R.drawable.ic_ui_download),
            Map.entry(R.string.zip_edit_add_files, R.drawable.ic_ui_add), Map.entry(R.string.refresh, R.drawable.ic_ui_refresh),
            Map.entry(R.string.search_recursive, R.drawable.ic_ui_search), Map.entry(R.string.remove, R.drawable.ic_ui_close),
            Map.entry(R.string.container_action, R.drawable.ic_ui_key), Map.entry(R.string.archive_password, R.drawable.ic_ui_key),
            Map.entry(R.string.check_random_access, R.drawable.ic_ui_info), Map.entry(R.string.conversion_open_inside, R.drawable.ic_ui_file),
            Map.entry(R.string.conversion_open_folder, R.drawable.ic_ui_folder), Map.entry(R.string.conversion_open_elsewhere, R.drawable.ic_ui_external),
            Map.entry(R.string.container_open_file, R.drawable.ic_ui_file), Map.entry(R.string.search_open_parent, R.drawable.ic_ui_folder));
    static void longAction(android.view.View view, String label, Runnable action) {
        view.setOnLongClickListener(item -> { action.run(); return true; });
        view.setAccessibilityDelegate(new android.view.View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(android.view.View item,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(item, info);
                var longClick = android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK;
                info.removeAction(longClick);
                info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                        longClick.getId(), label));
            }
        });
    }

    static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static RippleDrawable background(Context context, int fill, int ink) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(context, 6));
        return ripple(context, shape, ink);
    }

    static RippleDrawable ripple(Context context, android.graphics.drawable.Drawable shape, int ink) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(shape instanceof GradientDrawable gradient ? gradient.getCornerRadius() : dp(context, 6));
        return new RippleDrawable(ColorStateList.valueOf((ink & 0xffffff) | 0x44000000), shape, mask);
    }

    static Button icon(Context context, String glyph, int label, int ink, int fill, Runnable action) {
        Button button = button(context, ink, fill, ink);
        button.setTextSize(19);
        button.setGravity(android.view.Gravity.CENTER);
        setIcon(button, glyph, ink);
        button.setContentDescription(context.getString(label));
        button.setTooltipText(context.getString(label));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    static Button text(Context context, CharSequence label, int ink, int fill, int accent, Runnable action) {
        Button button = button(context, ink, fill, accent);
        button.setText(label);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    static Button text(Context context, int label, Runnable action) {
        return text(context, context.getText(label), context.getColor(R.color.ink_primary),
                context.getColor(R.color.surface_control), context.getColor(R.color.accent_teal), action);
    }

    static Button searchButton(Context context, Appearance.Palette palette, Runnable action) {
        Button button = text(context, context.getText(R.string.search_recursive), palette.foreground(),
                palette.tile(), palette.accent(), action);
        button.setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.START);
        return button;
    }

    static void describe(Button button, CharSequence label) {
        button.setContentDescription(label);
        button.setTooltipText(label);
    }

    static void updateSelectAll(Button button, boolean clear, int ink) {
        if (button.isSelected() != clear) {
            button.setSelected(clear);
            setIcon(button, clear ? "deselect_all" : "select_all", ink);
        }
        describe(button, button.getContext().getString(clear ? R.string.clear_selection : R.string.select_visible));
    }

    private static Button button(Context context, int ink, int fill, int accent) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setTextColor(buttonColors(ink));
        button.setMinWidth(dp(context, 48));
        button.setMinimumWidth(dp(context, 48));
        button.setMinHeight(dp(context, 48));
        button.setMinimumHeight(dp(context, 48));
        button.setPadding(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 4));
        button.setBackground(background(context, fill, accent));
        return button;
    }

    private static ColorStateList buttonColors(int ink) {
        return new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{(ink & 0xffffff) | 0x77000000, ink});
    }

    static void setIcon(Button button, String glyph, int ink) {
        ColorStateList colors = buttonColors(ink);
        var icon = switch (glyph) {
            case "←" -> R.drawable.ic_ui_up;
            case "↻" -> R.drawable.ic_ui_refresh;
            case "+" -> R.drawable.ic_ui_add;
            case "−" -> R.drawable.ic_ui_minus;
            case "⋮" -> R.drawable.ic_ui_more;
            case "⇅" -> R.drawable.ic_ui_sort;
            case "≡" -> R.drawable.ic_ui_filter;
            case "▦" -> R.drawable.ic_ui_grid;
            case "×" -> R.drawable.ic_ui_close;
            case "✓" -> R.drawable.ic_ui_check;
            case "↓" -> R.drawable.ic_ui_download;
            case "info" -> R.drawable.ic_ui_info;
            case "copy" -> R.drawable.ic_ui_copy;
            case "select_all" -> R.drawable.ic_ui_select_all;
            case "deselect_all" -> R.drawable.ic_ui_deselect_all;
            case "delete" -> R.drawable.ic_ui_delete;
            case "rename" -> R.drawable.ic_ui_rename;
            case "repeat_one" -> R.drawable.ic_ui_repeat_one;
            case "archive" -> R.drawable.ic_ui_archive;
            case ">_" -> R.drawable.ic_ui_terminal;
            case "share" -> R.drawable.ic_ui_share;
            case "convert" -> R.drawable.ic_ui_convert;
            case "paste" -> R.drawable.ic_ui_paste;
            case "save" -> R.drawable.ic_ui_save;
            case "▶" -> R.drawable.ic_ui_play;
            case "⏸" -> R.drawable.ic_ui_pause;
            case "⛶" -> R.drawable.ic_ui_fullscreen;
            case "↙" -> R.drawable.ic_ui_fullscreen_exit;
            case "‹" -> R.drawable.ic_ui_previous;
            case "›" -> R.drawable.ic_ui_next;
            default -> 0;
        };
        if (icon == 0) {
            button.setText(glyph);
            button.setTextColor(colors);
            button.setCompoundDrawablesRelative(null, null, null, null);
            button.setPadding(0, 0, 0, 0);
        } else {
            var drawable = button.getContext().getDrawable(icon).mutate();
            drawable.setTintList(colors);
            button.setText("");
            button.setCompoundDrawablesRelativeWithIntrinsicBounds(drawable, null, null, null);
            int inset = dp(button.getContext(), 12);
            button.setPadding(inset, 0, inset, 0);
        }
    }

    static AlertDialog.Builder menu(AlertDialog.Builder builder, CharSequence[] actions,
            DialogInterface.OnClickListener selected) {
        return builder.setAdapter(new ActionRows(builder.getContext(), actions, null), selected);
    }

    static AlertDialog.Builder menu(AlertDialog.Builder builder, java.util.Map<Integer, Runnable> actions) {
        int[] ids = actions.keySet().stream().mapToInt(Integer::intValue).toArray();
        return menu(builder, ids, (dialog, position) -> actions.get(ids[position]).run());
    }

    static AlertDialog.Builder menu(AlertDialog.Builder builder, int[] actions, DialogInterface.OnClickListener selected) {
        var context = builder.getContext();
        var labels = java.util.Arrays.stream(actions).mapToObj(context::getText).toArray(CharSequence[]::new);
        return builder.setAdapter(new ActionRows(context, labels, actions), selected);
    }

    private static final class ActionRows extends ArrayAdapter<CharSequence> {
        private final int[] ids;
        ActionRows(Context context, CharSequence[] labels, int[] ids) {
            super(context, R.layout.menu_action, labels);
            this.ids = ids;
        }

        @Override public View getView(int position, View reusable, ViewGroup parent) {
            var row = (LinearLayout) reusable;
            var context = getContext();
            if (row == null) {
                row = new LinearLayout(context);
                row.setPaddingRelative(dp(context, 12), dp(context, 3), dp(context, 12), dp(context, 3));
                var label = new TextView(context);
                label.setMinHeight(dp(context, 50));
                label.setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.START);
                label.setPaddingRelative(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10));
                label.setTextSize(15);
                label.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
                label.setDuplicateParentStateEnabled(true);
                row.addView(label, new LinearLayout.LayoutParams(-1, -2));
            }
            var label = (TextView) row.getChildAt(0);
            int action = ids == null ? 0 : ids[position];
            boolean destructive = action == R.string.delete;
            var palette = Appearance.palette(context);
            int tint = destructive ? context.getColor(R.color.menu_danger) : palette.accent();
            label.setTextColor(destructive ? tint : palette.foreground());
            label.setText(getItem(position));
            var fill = new GradientDrawable();
            fill.setColor(palette.tile());
            fill.setCornerRadius(dp(context, 14));
            label.setBackground(ripple(context, fill, tint));
            int symbol = MENU_ICONS.getOrDefault(action, 0);
            var icon = symbol == 0 ? null : context.getDrawable(symbol).mutate();
            if (icon != null) icon.setTint(tint);
            label.setCompoundDrawablePadding(dp(context, 12));
            label.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
            return row;
        }
    }

    static LinearLayout column(Context context, int widthDp) {
        return new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int maxWidth = dp(context, widthDp);
                if (MeasureSpec.getSize(widthSpec) > maxWidth) {
                    widthSpec = MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.getMode(widthSpec));
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
    }

    private UiControls() {}
}
