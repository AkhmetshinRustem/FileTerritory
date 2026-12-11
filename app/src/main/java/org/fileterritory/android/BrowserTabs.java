package org.fileterritory.android;

import android.app.AlertDialog;
import android.content.Context;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

final class BrowserTabs extends HorizontalScrollView {
    private static final int LIMIT = 12;
    private final LinearLayout strip;
    private final ArrayList<String> folders = new ArrayList<>();
    private final Appearance.Palette palette;
    private final Function<String, String> label;
    private final Consumer<String> open;
    private final BooleanSupplier canNavigate;
    private int selected;
    private List<String> previousFolders;
    private int previousSelection;

    BrowserTabs(Context context, Appearance.Palette palette, String initial, Function<String, String> label,
            BooleanSupplier canNavigate, Consumer<String> open) {
        super(context);
        this.palette = palette;
        this.label = label;
        this.open = open;
        this.canNavigate = canNavigate;
        setHorizontalScrollBarEnabled(false);
        strip = new LinearLayout(context);
        addView(strip);
        folders.add(initial);
        render();
    }

    void update(String folder) {
        previousFolders = null;
        folders.set(selected, folder);
        render();
    }

    List<String> folders() { return List.copyOf(folders); }
    int selectedFolder() { return selected; }

    void restore(List<String> saved, int index) {
        if (saved.isEmpty() || saved.size() > LIMIT || index < 0 || index >= saved.size()) return;
        folders.clear();
        folders.addAll(saved);
        selected = index;
        render();
    }

    void navigationFailed() {
        if (previousFolders == null) return;
        folders.clear();
        folders.addAll(previousFolders);
        selected = previousSelection;
        previousFolders = null;
        render();
    }

    private void checkpoint() {
        previousFolders = List.copyOf(folders);
        previousSelection = selected;
    }

    void duplicate(String folder) {
        if (!canNavigate.getAsBoolean()) return;
        if (folders.size() >= LIMIT) {
            android.widget.Toast.makeText(getContext(), R.string.browser_tab_limit, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        checkpoint();
        folders.add(folder);
        selected = folders.size() - 1;
        render();
        open.accept(folder);
    }

    private void render() {
        strip.removeAllViews();
        var context = getContext();
        for (int i = 0; i < folders.size(); i++) {
            int index = i;
            String name = label.apply(folders.get(i));
            var button = UiControls.text(context, name, palette.foreground(), index == selected ? palette.tile() : palette.panel(),
                    palette.accent(), () -> activate(index));
            button.setSelected(index == selected);
            button.setMaxLines(1);
            button.setMaxWidth(UiControls.dp(context, 216));
            if (folders.size() > 1) UiControls.longAction(button, context.getString(R.string.close_named_tab, name), () ->
                    confirmClose(index, name));
            strip.addView(button);
        }
    }

    private void activate(int index) {
        if (index == selected || !canNavigate.getAsBoolean()) return;
        checkpoint();
        selected = index;
        render();
        open.accept(folders.get(index));
    }

    private void close(int index) {
        if (!canNavigate.getAsBoolean() || folders.size() < 2) return;
        if (index == selected) checkpoint();
        folders.remove(index);
        if (index == selected) {
            selected = Math.min(index, folders.size() - 1);
            render();
            open.accept(folders.get(selected));
        } else {
            if (index < selected) selected--;
            render();
        }
    }

    private void confirmClose(int index, String name) {
        if (!canNavigate.getAsBoolean()) return;
        new CaptureProtection.DialogBuilder(getContext()).setTitle(name).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.close_tab, (dialog, which) -> close(index)).show();
    }

    void enableTabs(boolean enabled) {
        for (int i = 0; i < strip.getChildCount(); i++) {
            View child = strip.getChildAt(i);
            child.setEnabled(enabled);
        }
    }
}
