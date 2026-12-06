package org.fileterritory.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

final class FileGridAdapter<T> extends BaseAdapter {
    private final Context context;
    private final int foreground, muted, accent, tileColor;
    private final boolean compact, bold;
    private final float fontScale;
    private final Function<T, String> name, details, mime;
    private final Predicate<T> selected, directory;
    private final BiConsumer<T, Boolean> select;
    private final BiConsumer<ImageView, T> thumbnail;
    private final Consumer<T> open, menu;
    private List<T> entries = List.of();

    FileGridAdapter(Context context, int foreground, int muted,
            int accent, int tileColor, boolean compact, float fontScale, boolean bold,
            Function<T, String> name, Function<T, String> details, Function<T, String> mime,
            Predicate<T> directory, Predicate<T> selected, BiConsumer<T, Boolean> select,
            Consumer<T> open, Consumer<T> menu, BiConsumer<ImageView, T> thumbnail) {
        this.context = context;
        this.foreground = foreground;
        this.muted = muted;
        this.accent = accent;
        this.tileColor = tileColor;
        this.compact = compact;
        this.fontScale = fontScale;
        this.bold = bold;
        this.name = name;
        this.details = details;
        this.mime = mime;
        this.directory = directory;
        this.selected = selected;
        this.select = select;
        this.open = open;
        this.menu = menu;
        this.thumbnail = thumbnail;
    }

    void submit(List<T> entries) {
        this.entries = List.copyOf(entries);
        notifyDataSetChanged();
    }

    @Override public int getCount() { return entries.size(); }
    @Override public T getItem(int position) { return entries.get(position); }
    @Override public long getItemId(int position) { return position; }

    @SuppressWarnings("unchecked")
    @Override public View getView(int position, View reusable, ViewGroup parent) {
        Tile tile = reusable != null ? (Tile) reusable : new Tile();
        T entry = getItem(position);
        String title = name.apply(entry);
        tile.name.setText(title);
        String summary = details.apply(entry);
        tile.details.setText(summary);
        tile.info.setContentDescription(title + ", " + summary);
        tile.info.setOnClickListener(view -> open.accept(entry));
        UiControls.longAction(tile.info, context.getString(R.string.item_actions, title), () -> menu.accept(entry));
        boolean checked = selected.test(entry);
        String type = mime.apply(entry);
        boolean video = type != null && type.startsWith("video/");
        if (compact) {
            tile.more.setContentDescription(context.getString(R.string.item_actions, title));
            tile.more.setOnClickListener(view -> menu.accept(entry));
            tile.check.setOnCheckedChangeListener(null);
            tile.check.setChecked(checked);
            tile.check.setContentDescription(context.getString(R.string.select_item, title));
            tile.check.setOnCheckedChangeListener((button, value) -> select.accept(entry, value));
        } else {
            tile.info.setSelected(checked);
            ((GalleryCell) tile.preview).showBadge(checked, video);
        }
        tile.symbol.setText(directory.test(entry) ? "▣" : video ? "▶" : "▫");
        thumbnail.accept(tile.image, entry);
        return tile;
    }

    private int dp(int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    private final class Tile extends LinearLayout {
        final LinearLayout info;
        final TextView name, details, symbol, more;
        final CheckBox check;
        final ImageView image;
        final FrameLayout preview;

        Tile() {
            super(context);
            setOrientation(compact ? HORIZONTAL : VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(UiControls.background(context, tileColor, accent));
            setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
            info = new LinearLayout(context);
            info.setOrientation(compact ? HORIZONTAL : VERTICAL);
            info.setGravity(Gravity.CENTER_VERTICAL);
            info.setFocusable(true);

            preview = compact ? new FrameLayout(context) : new GalleryCell(context);
            symbol = text(30, accent);
            symbol.setGravity(Gravity.CENTER);
            symbol.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            preview.addView(symbol, new FrameLayout.LayoutParams(-1, -1));
            image = new ImageView(context);
            image.setScaleType(compact ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            preview.addView(image, new FrameLayout.LayoutParams(-1, -1));
            name = text(14, foreground);
            details = text(12, muted);
            LinearLayout labels = new LinearLayout(context);
            labels.setOrientation(VERTICAL);
            labels.addView(name);
            labels.addView(details);
            if (compact) {
                info.addView(preview, new LayoutParams(dp(52), dp(48)));
                info.addView(labels, new LayoutParams(0, -2, 1));
                info.setMinimumHeight(dp(56));
                addView(info, new LayoutParams(0, -2, 1));
            } else {
                GalleryCell.compactLabel(name, 11, fontScale);
                GalleryCell.compactLabel(details, 10, fontScale);
                labels.setPadding(0, dp(2), 0, dp(3));
                info.addView(preview, new LayoutParams(-1, -2));
                info.addView(labels);
                addView(info);
                check = null;
                more = null;
                return;
            }

            LinearLayout controls = new LinearLayout(context);
            check = new CheckBox(context);
            check.setButtonTintList(ColorStateList.valueOf(accent));
            check.setMinWidth(dp(48));
            check.setMinHeight(dp(48));
            controls.addView(check, new LayoutParams(dp(48), -2));
            more = UiControls.icon(context, "⋮", R.string.properties, foreground,
                    android.graphics.Color.TRANSPARENT, () -> {});
            controls.addView(more, new LayoutParams(dp(48), -2));
            addView(controls);
        }

        private TextView text(int size, int color) {
            TextView view = new TextView(context);
            view.setTextSize(size * fontScale);
            if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
            view.setTextColor(color);
            view.setSingleLine(true);
            view.setEllipsize(TextUtils.TruncateAt.END);
            view.setPadding(dp(6), 0, dp(6), 0);
            return view;
        }
    }
}

