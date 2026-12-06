package org.fileterritory.android;

import android.app.AlertDialog;
import android.content.Context;
import android.text.format.Formatter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.Date;

final class ItemProperties {
    record FolderDetails(Context context, TextView sizeView, TextView fileCount, TextView folderCount) {
        void update(FolderSizes.Result result) {
            sizeView.setText(folderSize(context, result));
            fileCount.setText(count(context, result, result == null ? -1 : result.files()));
            folderCount.setText(count(context, result, result == null ? -1 : result.folders()));
        }
    }
    private final Context context;
    private final LinearLayout rows;
    private final ScrollView scroll;

    ItemProperties(Context context, String name, boolean directory, String mime) {
        this.context = context;
        rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        int side = UiControls.dp(context, 24);
        rows.setPadding(side, UiControls.dp(context, 12), side, UiControls.dp(context, 8));
        scroll = new ScrollView(context);
        scroll.addView(rows);
        add(R.string.sort_name, name);
        add(R.string.property_type, context.getString(directory ? R.string.folder : R.string.property_file));
        if (!directory) {
            String extension = FileTypes.extension(name);
            if (!extension.isEmpty()) add(R.string.property_extension, "." + extension);
            if (mime != null && !mime.isBlank()) add(R.string.property_mime, mime);
        }
    }

    TextView add(int label, CharSequence value) {
        TextView heading = new TextView(context);
        heading.setText(label);
        heading.setTextSize(13);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        rows.addView(heading);
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(16);
        text.setPadding(0, UiControls.dp(context, 2), 0, UiControls.dp(context, 12));
        rows.addView(text);
        return text;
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
        return new AlertDialog.Builder(context).setTitle(R.string.properties).setView(scroll);
    }

    static String size(Context context, long bytes) {
        return bytes < 0 ? context.getString(R.string.unknown)
                : context.getString(R.string.property_size_bytes, Formatter.formatFileSize(context, bytes),
                        NumberFormat.getIntegerInstance().format(bytes));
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
        String count = NumberFormat.getIntegerInstance().format(value);
        return result.state() == FolderSizes.State.EXACT ? count : context.getString(R.string.property_count_at_least, count);
    }
}
