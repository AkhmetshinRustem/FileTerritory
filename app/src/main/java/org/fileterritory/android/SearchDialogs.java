package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import java.util.function.Consumer;

final class SearchDialogs {
    static void prompt(Activity activity, Consumer<String> confirmed) {
        prompt(activity, null, (query, options) -> confirmed.accept(query));
    }

    static void prompt(Activity activity, String location, java.util.function.BiConsumer<String, FolderSearch.Options> confirmed) {
        var palette = Appearance.palette(activity);
        var form = new android.widget.LinearLayout(activity);
        form.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padding = UiControls.dp(activity, 18);
        form.setPadding(padding, UiControls.dp(activity, 8), padding, 0);
        if (location != null) {
            var path = new android.widget.TextView(activity);
            path.setText(location);
            path.setTextColor(palette.accent());
            path.setMaxLines(2);
            path.setEllipsize(android.text.TextUtils.TruncateAt.START);
            form.addView(path);
        }
        var query = new EditText(activity);
        query.setSingleLine(true);
        query.setHint(R.string.search_recursive_hint);
        query.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        query.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_SEARCH);
        query.setSaveEnabled(false);
        query.setTextColor(palette.foreground());
        query.setHintTextColor(palette.muted());
        query.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_ui_search, 0, 0, 0);
        query.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(palette.accent()));
        query.setCompoundDrawablePadding(UiControls.dp(activity, 10));
        form.addView(query);
        var kind = new android.widget.Spinner(activity);
        var types = new android.widget.ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, new String[]{
                activity.getString(R.string.filter_all), activity.getString(R.string.search_files_only), activity.getString(R.string.filter_folders)});
        kind.setAdapter(types);
        if (location != null) form.addView(kind);
        var nested = new android.widget.CheckBox(activity);
        nested.setText(R.string.search_nested);
        nested.setTextColor(palette.foreground());
        nested.setChecked(true);
        if (location != null) form.addView(nested);
        var exact = new android.widget.CheckBox(activity);
        exact.setText(R.string.search_exact);
        exact.setTextColor(palette.foreground());
        if (location != null) form.addView(exact);
        var contents = new android.widget.CheckBox(activity);
        contents.setText(R.string.search_contents);
        contents.setTextColor(palette.foreground());
        contents.setChecked(false);
        if (location != null) {
            form.addView(contents);
            kind.setContentDescription(activity.getString(R.string.filter_label));
            kind.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View selected, int position, long id) {
                    contents.setEnabled(position != FolderSearch.Kind.FOLDERS.ordinal());
                }
                @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
            });
        }
        contents.setOnCheckedChangeListener((view, checked) ->
                query.setHint(checked ? R.string.search_recursive : R.string.search_recursive_hint));
        var scroll = new android.widget.ScrollView(activity);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.search_recursive)
                .setView(scroll)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.search_recursive, null).create();
        secure(dialog);
        Runnable apply = () -> {
            String name = query.getText().toString().trim();
            if (name.isEmpty()) {
                query.setError(query.getHint());
                return;
            }
            dialog.dismiss();
            int mode = Math.max(0, kind.getSelectedItemPosition());
            confirmed.accept(name, new FolderSearch.Options(FolderSearch.Kind.values()[mode], exact.isChecked(),
                    nested.isChecked(), contents.isEnabled() && contents.isChecked()));
        };
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> apply.run());
        query.requestFocus();
        query.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            apply.run();
            return true;
        });
    }

    static <T> void showResults(Activity activity, FolderSearch.Result<T> result,
            Consumer<FolderSearch.Match<T>> selected) {
        String title = activity.getString(R.string.search_found, result.matches().size());
        if (result.limited() || result.inaccessible() > 0) title += " · " + activity.getString(R.string.search_partial);
        var builder = new AlertDialog.Builder(activity).setTitle(title).setNegativeButton(R.string.close, null);
        if (result.matches().isEmpty()) builder.setMessage(R.string.no_matches);
        else {
            var palette = Appearance.palette(activity);
            var rows = new android.widget.ArrayAdapter<FolderSearch.Match<T>>(activity, android.R.layout.simple_list_item_2,
                    android.R.id.text1, result.matches()) {
                @Override public android.view.View getView(int position, android.view.View reusable, android.view.ViewGroup parent) {
                    var view = super.getView(position, reusable, parent);
                    var item = getItem(position);
                    var name = (android.widget.TextView) view.findViewById(android.R.id.text1);
                    var path = (android.widget.TextView) view.findViewById(android.R.id.text2);
                    name.setText(item.entry().name());
                    name.setTextColor(palette.foreground());
                    name.setCompoundDrawablesRelativeWithIntrinsicBounds(item.entry().directory()
                            ? R.drawable.ic_ui_folder : R.drawable.ic_ui_file, 0, 0, 0);
                    name.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(palette.accent()));
                    name.setCompoundDrawablePadding(UiControls.dp(activity, 8));
                    String relative = item.path();
                    int slash = relative.lastIndexOf('/');
                    String parentName = slash < 0 ? item.parent().name() : relative.substring(0, slash);
                    path.setText(item.content() == null ? parentName : parentName + "\n" + item.content().snippet());
                    path.setTextColor(palette.muted());
                    path.setSingleLine(item.content() == null);
                    path.setMaxLines(item.content() == null ? 1 : 3);
                    path.setEllipsize(item.content() == null ? android.text.TextUtils.TruncateAt.START : android.text.TextUtils.TruncateAt.END);
                    return view;
                }
            };
            builder.setAdapter(rows, (dialog, which) -> selected.accept(result.matches().get(which)));
        }
        secure(builder.create());
    }

    private static void secure(AlertDialog dialog) {
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private SearchDialogs() {}
}
