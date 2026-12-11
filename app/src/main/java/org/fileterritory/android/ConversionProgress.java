package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.os.SystemClock;
import android.text.format.DateUtils;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.concurrent.atomic.AtomicBoolean;

final class ConversionProgress {
    private final Activity activity;
    private final AlertDialog dialog;
    private final ProgressBar bar;
    private final TextView stage, detail;
    private final long started = SystemClock.elapsedRealtime();
    private final android.os.Handler clock = new android.os.Handler(android.os.Looper.getMainLooper());
    private FileConverter.Progress latest;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!dialog.isShowing()) return;
            showDetail(latest);
            clock.postDelayed(this, 1000);
        }
    };

    ConversionProgress(Activity activity, int title, String name, String format, AtomicBoolean stopped) {
        this.activity = activity;
        var palette = Appearance.palette(activity);
        var card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        int padding = UiControls.dp(activity, 16);
        card.setPadding(padding, padding, padding, padding);
        card.setBackground(Appearance.card(activity, palette, Appearance.effects(activity)));
        var file = new TextView(activity);
        String filename = name == null ? "" : name;
        file.setText(format.isEmpty() ? filename : filename + " → " + format);
        if (filename.isBlank() && format.isEmpty()) file.setVisibility(android.view.View.GONE);
        file.setTextSize(16);
        file.setTextColor(palette.foreground());
        file.setMaxLines(2);
        card.addView(file);
        stage = new TextView(activity);
        stage.setPadding(0, padding, 0, 0);
        stage.setTextColor(palette.accent());
        stage.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        card.addView(stage);
        bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        var tint = ColorStateList.valueOf(palette.accent());
        bar.setIndeterminateTintList(tint);
        bar.setProgressTintList(tint);
        card.addView(bar, new LinearLayout.LayoutParams(-1, UiControls.dp(activity, 18)));
        detail = new TextView(activity);
        detail.setTextColor(palette.muted());
        card.addView(detail);
        var container = new android.widget.FrameLayout(activity);
        container.setPadding(padding, 0, padding, 0);
        container.addView(card);
        var builder = new CaptureProtection.DialogBuilder(activity).setTitle(title).setView(container).setCancelable(false);
        if (stopped != null) builder.setNegativeButton(R.string.cancel, null);
        dialog = builder.show();
        if (stopped != null) dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view -> {
            stopped.set(true);
            view.setEnabled(false);
            stage.setText(R.string.transfer_stopping);
        });
        update(new FileConverter.Progress(R.string.conversion_reading, 0, 0, 0));
        dialog.setOnDismissListener(d -> clock.removeCallbacks(tick));
        clock.postDelayed(tick, 1000);
    }

    void update(FileConverter.Progress progress) {
        if (!dialog.isShowing()) return;
        latest = progress;
        if (!android.text.TextUtils.equals(stage.getText(), activity.getText(progress.phase()))) {
            stage.setText(progress.phase());
        }
        boolean measured = progress.total() > 0;
        bar.setIndeterminate(!measured);
        if (measured) {
            bar.setMax(progress.total());
            bar.setProgress(progress.done(), true);
        }
        showDetail(progress);
    }

    private void showDetail(FileConverter.Progress progress) {
        String elapsed = DateUtils.formatElapsedTime((SystemClock.elapsedRealtime() - started) / 1000);
        String info = activity.getString(R.string.conversion_elapsed, elapsed);
        if (progress.total() > 0) info = activity.getString(
                progress.phase() == R.string.delete ? R.string.transfer_position : R.string.pdf_ocr_progress,
                progress.done(), progress.total()) + "\n" + info;
        else if (progress.mediaMillis() > 0) info = activity.getString(R.string.conversion_media_position,
                DateUtils.formatElapsedTime(progress.mediaMillis() / 1000)) + "\n" + info;
        detail.setText(info);
    }

    void dismiss() { dialog.dismiss(); }
}
