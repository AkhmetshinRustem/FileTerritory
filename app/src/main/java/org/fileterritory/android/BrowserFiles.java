package org.fileterritory.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.AbsListView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ListView;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** List and grid rendering shared by archive and network browsers. */
final class BrowserFiles<T> extends FrameLayout {
    private final Appearance.Palette palette;
    private final Function<T, String> name, details, mime;
    private final Predicate<T> directory;
    private final Consumer<T> open, menu;
    private final Runnable changed;
    private final BiConsumer<ImageView, T> thumbnails;
    private final SharedPreferences settings;
    private final Set<T> selected = new LinkedHashSet<>();
    private List<T> entries = List.of();
    private AbsListView list;
    private FileGridAdapter<T> adapter;
    private boolean grid;
    private Integer userMode;

    BrowserFiles(Context context, Appearance.Palette palette, Function<T, String> name, Function<T, String> details,
            Function<T, String> mime, Predicate<T> directory, Consumer<T> open, Consumer<T> menu,
            BiConsumer<ImageView, T> thumbnails, Runnable changed) {
        super(context);
        this.palette = palette;
        this.name = name;
        this.details = details;
        this.mime = mime;
        this.directory = directory;
        this.open = open;
        this.menu = menu;
        this.changed = changed;
        this.thumbnails = thumbnails;
        settings = context.getSharedPreferences("settings", 0);
        grid = settings.getInt("display_mode", 0) == 2;
        rebuild();
    }

    private void rebuild() {
        int first = list == null ? 0 : list.getFirstVisiblePosition();
        var context = getContext();
        if (grid) {
            var tiles = new AdaptiveFileGrid(context, 112);
            int gap = UiControls.dp(context, 2);
            tiles.setHorizontalSpacing(gap);
            tiles.setVerticalSpacing(gap);
            tiles.setPadding(gap, gap, gap, gap);
            list = tiles;
        } else {
            var rows = new ListView(context);
            rows.setItemsCanFocus(true);
            list = rows;
        }
        adapter = new FileGridAdapter<>(context, palette.foreground(), palette.muted(), palette.accent(),
                grid ? palette.tile() : palette.background(), !grid, settings.getInt("font_percent", 100) / 100f,
                settings.getBoolean("font_bold", false), name, details, mime, directory,
                selected::contains, this::mark, item -> {
                    if (grid && !selected.isEmpty()) mark(item, !selected.contains(item));
                    else open.accept(item);
                }, menu, thumbnails);
        list.setAdapter(adapter);
        removeAllViews();
        addView(list, new LayoutParams(-1, -1));
        adapter.submit(entries);
        list.setSelection(first);
    }

    void submit(List<T> items) {
        entries = List.copyOf(items);
        selected.retainAll(entries);
        if (!updateLayout()) adapter.submit(entries);
        changed.run();
    }

    private boolean updateLayout() {
        int mode = displayMode();
        long photos = mode == 0 ? entries.stream().filter(item -> {
            String type = mime.apply(item);
            return type != null && type.startsWith("image/");
        }).count() : 0;
        boolean layout = mode == 2 || mode == 0 && photos >= 6 && photos * 2 >= entries.size();
        if (layout == grid) return false;
        grid = layout;
        rebuild();
        return true;
    }

    void chooseLayout(boolean secure) {
        FileViewOptions.display(getContext(), palette, secure, displayMode(), mode -> {
            userMode = mode;
            updateLayout();
            list.requestLayout();
        });
    }

    private int displayMode() { return userMode == null ? settings.getInt("display_mode", 0) : userMode; }
    Integer layoutPreference() { return userMode; }
    void restoreLayout(Integer preference) { userMode = preference; }
    AbsListView list() { return list; }
    void refreshThumbnails() { adapter.notifyDataSetChanged(); }
    List<T> selection() { return List.copyOf(selected); }
    void restoreSelection(java.util.function.Predicate<T> matches) {
        selected.clear();
        for (T entry : entries) if (matches.test(entry)) selected.add(entry);
        refreshSelection();
    }
    void select(T item) { mark(item, !selected.contains(item)); }
    void toggleAll() {
        if (selected.size() == entries.size()) selected.clear();
        else selected.addAll(entries);
        refreshSelection();
    }
    void clearSelection() {
        if (selected.isEmpty()) return;
        selected.clear();
        refreshSelection();
    }
    private void mark(T item, boolean value) {
        if (value) selected.add(item);
        else selected.remove(item);
        refreshSelection();
    }
    private void refreshSelection() { adapter.notifyDataSetChanged(); changed.run(); }
}
