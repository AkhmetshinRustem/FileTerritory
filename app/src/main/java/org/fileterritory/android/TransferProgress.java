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
    private final Object gate = new Object();
    private boolean paused;
    private long pauseStart;
    private final int total;
    private final AlertDialog dialog;
    private final ProgressBar bar;
    private final LinearLayout content;
    private android.widget.ListView queue;
    private final TextView position, item, bytes;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private int completed;
    private String currentName = "";
    private long transferred, nextUpdate;
    private volatile long started;

    TransferProgress(Activity activity, boolean moving, int total) {
        this.activity = activity;
        this.total = total;
        content = new LinearLayout(activity);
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
        var toggle = UiControls.text(activity, R.string.media_pause, () -> {});
        toggle.setOnClickListener(v -> {
            synchronized (gate) {
                paused = !paused;
                if (paused) pauseStart = SystemClock.elapsedRealtime();
                else {
                    started += SystemClock.elapsedRealtime() - pauseStart;
                    gate.notifyAll();
                }
                toggle.setText(paused ? R.string.transfer_resume : R.string.media_pause);
                toggle.setSelected(paused);
            }
        });
        content.addView(toggle);
        dialog.setOnDismissListener(d -> cancel());
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view -> {
            cancel();
            toggle.setEnabled(false);
            view.setEnabled(false);
            item.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
            item.setText(R.string.transfer_stopping);
        });
    }

    void showQueue(java.util.List<String> names) {
        if (names.size() < 2 || names.size() != total) return;
        var palette = Appearance.palette(activity);
        queue = new android.widget.ListView(activity);
        queue.setChoiceMode(android.widget.ListView.CHOICE_MODE_SINGLE);
        queue.setAdapter(new android.widget.ArrayAdapter<String>(activity,
                android.R.layout.simple_list_item_activated_1, names) {
            @Override public boolean isEnabled(int position) { return false; }
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public android.view.View getView(int index, android.view.View recycled, android.view.ViewGroup parent) {
                TextView row = (TextView) super.getView(index, recycled, parent);
                row.setTextColor(index == queue.getCheckedItemPosition() ? palette.accent() : palette.foreground());
                row.setText(java.text.NumberFormat.getIntegerInstance().format(index + 1) + "  " + getItem(index));
                row.setSingleLine();
                row.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                return row;
            }
        });
        int height = Math.min(UiControls.dp(activity, 144), activity.getResources().getDisplayMetrics().heightPixels / 5);
        content.addView(queue, new LinearLayout.LayoutParams(-1, height));
    }

    private void cancel() {
        synchronized (gate) {
            cancelled.set(true);
            gate.notifyAll();
        }
    }

    boolean cancelled() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            synchronized (gate) {
                while (paused && !cancelled.get()) {
                    try { gate.wait(500); }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return true;
                    }
                    if (activity.isDestroyed()) return true;
                }
            }
        }
        return cancelled.get();
    }

    void item(int index, String name) {
        completed = index;
        currentName = name;
        transferred = 0;
        nextUpdate = 0;
        started = SystemClock.elapsedRealtime();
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
        long elapsed = now - started;
        long rate = started > 0 && elapsed >= 500 ? (long) (count * 1000.0 / elapsed) : 0;
        activity.runOnUiThread(() -> {
            if (cancelled() || !dialog.isShowing()) return;
            if (queue != null && queue.getCheckedItemPosition() != processed) {
                queue.setItemChecked(processed, true);
                queue.smoothScrollToPosition(processed);
                queue.invalidateViews();
            }
            if (bar.getProgress() != processed) {
                position.setText(activity.getString(R.string.transfer_position, processed, total));
                bar.setProgress(processed);
            }
            if (!TextUtils.equals(item.getText(), name)) item.setText(name);
            bytes.setText(count > 0 ? activity.getString(R.string.transfer_written,
                    Formatter.formatFileSize(activity, count)) + (rate > 0 ? " · " +
                    Formatter.formatFileSize(activity, rate) + "/" + android.icu.text.MeasureFormat.getInstance(
                            activity.getResources().getConfiguration().getLocales().get(0),
                            android.icu.text.MeasureFormat.FormatWidth.NARROW)
                            .getUnitDisplayName(android.icu.util.MeasureUnit.SECOND) : "") : "");
        });
    }

    void dismiss() { dialog.dismiss(); }

    void stop() {
        cancel();
        dismiss();
    }
}
