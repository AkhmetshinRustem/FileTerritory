package org.fileterritory.android;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Button;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

final class PlaybackTimeline extends LinearLayout {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SeekBar seek;
    private final Button time;
    private final IntSupplier position;
    private final IntConsumer jump;
    private boolean ticking, tracking;
    private int duration;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!ticking) return;
            refresh();
            ui.postDelayed(this, 500);
        }
    };

    PlaybackTimeline(Context context, int textColor, IntSupplier position, IntConsumer jump, Runnable chooseTime) {
        super(context);
        this.position = position;
        this.jump = jump;
        setOrientation(HORIZONTAL);
        setGravity(android.view.Gravity.CENTER_VERTICAL);
        seek = new SeekBar(context);
        seek.setContentDescription(context.getString(R.string.media_seek));
        seek.setMinimumHeight(UiControls.dp(context, 48));
        seek.setEnabled(false);
        addView(seek, new LayoutParams(0, -2, 1));
        time = UiControls.text(context, "", textColor, android.graphics.Color.TRANSPARENT, textColor, chooseTime);
        time.setTextSize(12);
        time.setEnabled(false);
        time.setTooltipText(context.getString(R.string.media_jump));
        addView(time);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (!user) return;
                setTime(value);
                if (!tracking && duration > 0) jump.accept(value);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { tracking = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                tracking = false;
                if (duration > 0) jump.accept(bar.getProgress());
            }
        });
        setTime(0);
    }

    void configure(int total) {
        duration = Math.max(0, total);
        seek.setMax(duration);
        seek.setKeyProgressIncrement(Math.max(1000, Math.min(10000, duration / 20)));
        seek.setEnabled(duration > 0);
        time.setEnabled(duration > 0);
        refresh();
    }

    void start() {
        if (ticking) return;
        ticking = true;
        tick.run();
    }

    void stop() {
        ticking = false;
        ui.removeCallbacks(tick);
        refresh();
    }

    void refresh() {
        if (tracking || duration <= 0) { if (!tracking) setTime(0); return; }
        int current;
        try { current = Math.max(0, Math.min(duration, position.getAsInt())); }
        catch (IllegalStateException unavailable) { current = 0; }
        seek.setProgress(current);
        setTime(current);
    }

    void showPosition(int position) {
        seek.setProgress(position);
        setTime(position);
    }

    private void setTime(int current) {
        var context = getContext();
        String text = context.getString(R.string.media_elapsed, format(current), format(duration));
        if (android.text.TextUtils.equals(time.getText(), text)) return;
        time.setText(text);
        time.setContentDescription(text + " · " + context.getString(R.string.media_jump));
    }

    static String format(int milliseconds) {
        int seconds = milliseconds / 1000;
        if (seconds >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    @Override protected void onDetachedFromWindow() {
        ticking = false;
        ui.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }
}
