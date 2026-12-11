package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;

/** A folder picker backed by the application's existing local storage provider. */
final class LocalFolderPicker {
    private record Folder(String id, String name, boolean directory) {}
    private final Activity owner;
    private final Executor worker;
    private final Uri tree;
    private final BiConsumer<String, String> selected;
    private final ArrayList<Folder> path = new ArrayList<>();
    private java.util.function.BiPredicate<String,String> eligible;
    private List<Folder> children = List.of();
    private AlertDialog dialog;
    private ArrayAdapter<String> rows;
    private Button add, up;
    private TextView title, breadcrumb;
    private int generation;

    LocalFolderPicker(Activity owner, Executor worker, Uri tree, String volume, BiConsumer<String, String> selected) {
        this.owner = owner;
        this.worker = worker;
        this.tree = tree;
        this.selected = selected;
        path.add(new Folder(DocumentsContract.getTreeDocumentId(tree), volume, true));
    }

    void showFiles(java.util.function.BiPredicate<String,String> filter) {
        eligible = filter;
        show();
    }


    void show() {
        var palette = Appearance.palette(owner);
        var heading = new LinearLayout(owner);
        heading.setOrientation(LinearLayout.VERTICAL);
        int margin = UiControls.dp(owner, 18);
        heading.setPaddingRelative(margin, margin, margin, UiControls.dp(owner, 10));
        title = new TextView(owner);
        title.setTextSize(20);
        title.setTextColor(palette.foreground());
        title.setAccessibilityHeading(true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(title);
        breadcrumb = new TextView(owner);
        breadcrumb.setTextSize(12);
        breadcrumb.setTextColor(palette.muted());
        breadcrumb.setSingleLine(true);
        breadcrumb.setEllipsize(TextUtils.TruncateAt.START);
        heading.addView(breadcrumb);
        rows = new ArrayAdapter<String>(owner, R.layout.menu_action, new ArrayList<>()) {
            @Override public boolean isEnabled(int position) { return position < children.size(); }

            @Override public View getView(int position, View reusable, ViewGroup parent) {
                LinearLayout row;
                if (reusable instanceof LinearLayout existing) {
                    row = existing;
                } else {
                    row = new LinearLayout(owner);
                    row.setPaddingRelative(UiControls.dp(owner, 12), UiControls.dp(owner, 3),
                            UiControls.dp(owner, 12), UiControls.dp(owner, 3));
                    var label = new TextView(owner);
                    label.setMinHeight(UiControls.dp(owner, 46));
                    label.setTextSize(15);
                    label.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                    label.setPaddingRelative(UiControls.dp(owner, 12), UiControls.dp(owner, 6),
                            UiControls.dp(owner, 12), UiControls.dp(owner, 6));
                    label.setCompoundDrawablePadding(UiControls.dp(owner, 10));
                    label.setMaxLines(2);
                    label.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(label, new LinearLayout.LayoutParams(-1, -2));
                }
                var label = (TextView) row.getChildAt(0);
                Folder item = position < children.size() ? children.get(position) : null;
                label.setText(getItem(position));
                label.setTextColor(item == null ? palette.muted() : palette.foreground());
                label.setBackground(item == null ? null : Appearance.card(owner, palette, Appearance.effects(owner)));
                int icon = item == null ? 0 : item.directory() ? R.drawable.ic_ui_folder : R.drawable.ic_ui_file;
                label.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0,
                        item != null && item.directory() ? R.drawable.ic_ui_next : 0, 0);
                label.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(palette.accent()));
                return row;
            }
        };
        dialog = new CaptureProtection.DialogBuilder(owner).setCustomTitle(heading)
                .setAdapter(rows, null).setPositiveButton(R.string.add_current_folder, null)
                .setNeutralButton(R.string.back, null).setNegativeButton(R.string.cancel, null).create();
        dialog.show();
        var window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new android.graphics.drawable.InsetDrawable(
                Appearance.card(owner, palette, Appearance.effects(owner)), UiControls.dp(owner, 8)));
        dialog.getListView().setDivider(null);
        dialog.getListView().setDividerHeight(0);
        add = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        up = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (eligible != null) add.setVisibility(android.view.View.GONE);
        add.setOnClickListener(view -> {
            Folder folder = path.get(path.size() - 1);
            dialog.dismiss();
            selected.accept(folder.id(), folder.name());
        });
        up.setOnClickListener(view -> {
            if (path.size() > 1) { path.remove(path.size() - 1); load(); }
        });
        dialog.getListView().setOnItemClickListener((parent, view, index, id) -> {
            if (index >= children.size()) return;
            Folder item = children.get(index);
            if (item.directory()) { path.add(item); load(); }
            else { dialog.dismiss(); selected.accept(item.id(), item.name()); }
        });
        load();
    }

    private void load() {
        int token = ++generation;
        Folder active = path.get(path.size() - 1);
        title.setText(active.name());
        breadcrumb.setVisibility(path.size() == 1 ? View.GONE : View.VISIBLE);
        if (path.size() > 1) breadcrumb.setText(String.join(" / ",
                path.subList(0, path.size() - 1).stream().map(Folder::name).toList()));
        add.setEnabled(false);
        up.setEnabled(path.size() > 1);
        children = List.of();
        showRows(List.of(owner.getString(R.string.loading)));
        worker.execute(() -> {
            List<Folder> result;
            try { result = folders(active.id()); }
            catch (RuntimeException | IOException failure) { result = null; }
            List<Folder> listed = result;
            owner.runOnUiThread(() -> {
                if (owner.isFinishing() || owner.isDestroyed() || !dialog.isShowing() || token != generation) return;
                if (listed == null) showRows(List.of(owner.getString(R.string.error)));
                else {
                    children = listed;
                    showRows(listed.isEmpty() ? List.of(owner.getString(R.string.no_items))
                            : listed.stream().map(Folder::name).toList());
                    add.setEnabled(true);
                }
            });
        });
    }

    private List<Folder> folders(String id) throws IOException {
        Uri query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
        try (var cursor = owner.getContentResolver().query(query, new String[]{Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (cursor == null) throw new IOException("Folder unavailable");
            var result = new ArrayList<Folder>();
            while (cursor.moveToNext()) {
                boolean directory = Document.MIME_TYPE_DIR.equals(cursor.getString(2));
                if (cursor.getString(1) != null && (directory || eligible != null && eligible.test(cursor.getString(1), cursor.getString(2)))) {
                    result.add(new Folder(cursor.getString(0), cursor.getString(1), directory));
                }
            }
            result.sort(Comparator.comparing(Folder::directory).reversed().thenComparing(Folder::name, String.CASE_INSENSITIVE_ORDER));
            return result;
        }
    }

    private void showRows(List<String> labels) {
        rows.setNotifyOnChange(false);
        rows.clear();
        rows.addAll(labels);
        rows.notifyDataSetChanged();
        dialog.getListView().setSelection(0);
    }
}
