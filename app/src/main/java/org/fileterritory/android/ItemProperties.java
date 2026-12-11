package org.fileterritory.android;

import android.app.AlertDialog;
import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.Date;

final class ItemProperties {
    private static final java.util.concurrent.Executor FILE_INFO = java.util.concurrent.Executors.newFixedThreadPool(2);
    record FolderDetails(Context context, TextView sizeView, TextView fileCount, TextView folderCount) {
        void update(FolderSizes.Result result) {
            sizeView.setText(folderSize(context, result));
            fileCount.setText(count(context, result, result == null ? -1 : result.files()));
            folderCount.setText(count(context, result, result == null ? -1 : result.folders()));
        }
    }
    private final Context context;
    private final Appearance.Palette palette;
    private final LinearLayout rows;
    private final ScrollView scroll;

    ItemProperties(Context context, String name, boolean directory, String mime) {
        this.context = context;
        palette = Appearance.palette(context);
        rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        int side = UiControls.dp(context, 16);
        rows.setPaddingRelative(side, UiControls.dp(context, 8), side, UiControls.dp(context, 8));
        scroll = new ScrollView(context);
        scroll.addView(rows);
        addHeader(name, directory, mime);
        if (!directory) {
            String extension = FileTypes.extension(name);
            if (!extension.isEmpty()) add(R.string.property_extension, "." + extension);
            if (mime != null && !mime.isBlank()) add(R.string.property_mime, mime);
        }
    }

    private void addHeader(String name, boolean directory, String mime) {
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackground(Appearance.card(context, palette, Appearance.effects(context)));
        int inset = UiControls.dp(context, 14);
        header.setPaddingRelative(inset, inset, inset, inset);
        ImageView icon = new ImageView(context);
        int glyph = directory ? R.drawable.ic_ui_folder : mime != null && mime.startsWith("image/") ? R.drawable.ic_ui_grid
                : mime != null && (mime.startsWith("audio/") || mime.startsWith("video/")) ? R.drawable.ic_ui_play
                : R.drawable.ic_ui_file;
        icon.setImageResource(glyph);
        icon.setColorFilter(palette.accent());
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int extent = UiControls.dp(context, 32);
        header.addView(icon, new LinearLayout.LayoutParams(extent, extent));
        LinearLayout caption = new LinearLayout(context);
        caption.setOrientation(LinearLayout.VERTICAL);
        caption.setPaddingRelative(inset, 0, 0, 0);
        TextView title = new TextView(context);
        title.setText(name);
        title.setTextSize(19);
        title.setTextColor(palette.foreground());
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setAccessibilityHeading(true);
        caption.addView(title);
        TextView type = new TextView(context);
        type.setText(directory ? R.string.folder : R.string.property_file);
        type.setTextSize(14);
        type.setTextColor(palette.muted());
        caption.addView(type);
        header.addView(caption, new LinearLayout.LayoutParams(0, -2, 1));
        var box = new LinearLayout.LayoutParams(-1, -2);
        box.bottomMargin = UiControls.dp(context, 8);
        rows.addView(header, box);
    }

    TextView add(int label, CharSequence value) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setScreenReaderFocusable(true);
        int horizontal = UiControls.dp(context, 12);
        int vertical = UiControls.dp(context, 7);
        row.setPaddingRelative(horizontal, vertical, horizontal, vertical);
        row.setBackground(UiControls.background(context, palette.panel(), palette.foreground()));
        TextView heading = new TextView(context);
        heading.setText(label);
        heading.setTextSize(13);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        heading.setTextColor(palette.muted());
        row.addView(heading);
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(16);
        text.setTextColor(palette.foreground());
        text.setPaddingRelative(0, UiControls.dp(context, 3), 0, 0);
        text.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        row.addView(text);
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.bottomMargin = UiControls.dp(context, 3);
        rows.addView(row, slot);
        return text;
    }

    void addIfPresent(int label, CharSequence value) {
        if (value != null && !value.toString().isBlank()) {
            add(label, value.length() > 2048 ? value.subSequence(0, 2048) : value);
        }
    }

    void fileSize(long bytes) {
        if (bytes >= 0) add(R.string.sort_size, size(context, bytes));
    }

    void modified(long millis) {
        add(R.string.sort_date, DateFormat.getDateTimeInstance(DateFormat.DEFAULT, DateFormat.DEFAULT,
                context.getResources().getConfiguration().getLocales().get(0)).format(new Date(millis)));
    }

    FolderDetails folder(FolderSizes.Result result) {
        var detail = new FolderDetails(context, add(R.string.sort_size, ""),
                add(R.string.property_file_count, ""), add(R.string.property_folder_count, ""));
        detail.update(result);
        return detail;
    }

    AlertDialog.Builder dialog() {
        return new CaptureProtection.DialogBuilder(context).setTitle(R.string.properties).setView(scroll);
    }

    void addControl(View view) {
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.topMargin = UiControls.dp(context, 4);
        rows.addView(view, slot);
    }

    static void showFile(Activity activity, Uri uri, String name, java.util.function.Consumer<ItemProperties> fill) {
        String title = name == null || name.isBlank() ? activity.getString(R.string.property_file) : name;
        var info = new ItemProperties(activity, title, false, FileTypes.mime(title, null));
        fill.accept(info);
        var dialog = info.dialog().setPositiveButton(R.string.close, null).create();
        dialog.show();
        if (uri == null || !"content".equals(uri.getScheme())) return;
        FILE_INFO.execute(() -> {
            FileInfo document = readFileInfo(activity, uri);
            activity.runOnUiThread(() -> {
                if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                info.fileSize(document.size());
                if (document.modified() > 0) info.modified(document.modified());
            });
        });
    }

    private record FileInfo(long size, long modified) {}

    private static FileInfo readFileInfo(Context context, Uri uri) {
        String modified = DocumentsContract.Document.COLUMN_LAST_MODIFIED;
        try (var row = context.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE, modified}, null, null, null)) {
            if (row != null && row.moveToFirst()) {
                int size = row.getColumnIndex(OpenableColumns.SIZE);
                int date = row.getColumnIndex(modified);
                if (size >= 0 || date >= 0) {
                    return new FileInfo(size >= 0 && !row.isNull(size) ? row.getLong(size) : -1,
                            date >= 0 && !row.isNull(date) ? row.getLong(date) : -1);
                }
            }
        } catch (RuntimeException ignored) { /* Try the standard openable column alone. */ }
        try (var row = context.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (row != null && row.moveToFirst() && !row.isNull(0)) return new FileInfo(row.getLong(0), -1);
        } catch (RuntimeException unavailable) { /* Optional metadata. */ }
        return new FileInfo(-1, -1);
    }

    static String size(Context context, long bytes) {
        return bytes < 0 ? context.getString(R.string.unknown)
                : context.getString(R.string.property_size_bytes, Formatter.formatFileSize(context, bytes),
                        numbers(context).format(bytes));
    }

    static String folderSize(Context context, FolderSizes.Result result) {
        if (result == null || result.state() == FolderSizes.State.UNAVAILABLE
                || (result.state() == FolderSizes.State.LIMIT && result.bytes() == 0)) {
            return FolderSizes.label(context, result);
        }
        String label = size(context, result.bytes());
        return result.state() == FolderSizes.State.EXACT ? label : context.getString(R.string.size_partial, label);
    }

    private static String count(Context context, FolderSizes.Result result, long value) {
        if (result == null) return context.getString(R.string.size_calculating);
        if (value < 0) return context.getString(R.string.property_unavailable);
        String count = numbers(context).format(value);
        return result.state() == FolderSizes.State.EXACT ? count : context.getString(R.string.property_count_at_least, count);
    }

    private static NumberFormat numbers(Context context) {
        return NumberFormat.getIntegerInstance(context.getResources().getConfiguration().getLocales().get(0));
    }
}
