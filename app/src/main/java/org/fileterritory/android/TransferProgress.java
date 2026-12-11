package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.concurrent.atomic.AtomicBoolean;

final class TransferProgress {
    private final Activity activity;
    private final int total;
    private final AlertDialog dialog;
    private final ProgressBar bar;
    private final TextView position, item, bytes;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private int completed;
    private String currentName = "";
    private long transferred, nextUpdate;

    TransferProgress(Activity activity, boolean moving, int total) {
        this.activity = activity;
        this.total = total;
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int inset = UiControls.dp(activity, 24);
        content.setPadding(inset, UiControls.dp(activity, 12), inset, 0);
        var palette = Appearance.palette(activity);
        position = new TextView(activity);
        position.setText(activity.getString(R.string.transfer_position, 0, total));
        position.setTextColor(palette.accent());
        position.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(position);
        bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(total);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(palette.accent()));
        bar.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        content.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        item = new TextView(activity);
        item.setTextColor(palette.foreground());
        item.setMaxLines(2);
        item.setEllipsize(TextUtils.TruncateAt.END);
        item.setText(R.string.loading);
        item.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(item);
        bytes = new TextView(activity);
        bytes.setTextColor(palette.muted());
        content.addView(bytes);
        dialog = new CaptureProtection.DialogBuilder(activity).setTitle(moving ? R.string.transfer_moving : R.string.transfer_copying)
                .setView(content).setNegativeButton(R.string.cancel, null).setCancelable(false).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view -> {
            cancelled.set(true);
            view.setEnabled(false);
            item.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
            item.setText(R.string.transfer_stopping);
        });
    }

    boolean cancelled() { return cancelled.get(); }

    void item(int index, String name) {
        completed = index;
        currentName = name;
        transferred = 0;
        nextUpdate = 0;
        publish();
    }

    void bytes(long transferred) {
        this.transferred = transferred;
        publish();
    }

    private void publish() {
        long now = SystemClock.elapsedRealtime();
        if (now < nextUpdate || cancelled()) return;
        nextUpdate = now + 200;
        int processed = completed;
        String name = currentName;
        long count = transferred;
        activity.runOnUiThread(() -> {
            if (cancelled() || !dialog.isShowing()) return;
            if (bar.getProgress() != processed) {
                position.setText(activity.getString(R.string.transfer_position, processed, total));
                bar.setProgress(processed);
            }
            if (!TextUtils.equals(item.getText(), name)) item.setText(name);
            bytes.setText(count > 0 ? activity.getString(R.string.transfer_written,
                    Formatter.formatFileSize(activity, count)) : "");
        });
    }

    void dismiss() { dialog.dismiss(); }

    void stop() {
        cancelled.set(true);
        dismiss();
    }
}
