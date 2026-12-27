package org.fileterritory.android;

import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

/** Continues a one-finger pan within the current content bounds. */
final class PanMomentum implements Runnable {
    interface Position { void set(int x, int y); }

    private final View view;
    private final Position position;
    private final OverScroller scroller;
    private final ViewConfiguration config;
    private VelocityTracker tracker;
    private float downX, downY;

    PanMomentum(View view, Position position) {
        this.view = view;
        this.position = position;
        scroller = new OverScroller(view.getContext());
        config = ViewConfiguration.get(view.getContext());
    }

    void stop() {
        view.removeCallbacks(this);
        scroller.forceFinished(true);
        if (tracker != null) tracker.recycle();
        tracker = null;
    }

    void track(MotionEvent event, float x, float y, float overflowX, float overflowY) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            stop();
            downX = event.getX();
            downY = event.getY();
            tracker = VelocityTracker.obtain();
        }
        if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() > 1) {
            stop();
            return;
        }
        if (tracker == null) return;
        tracker.addMovement(event);
        if (action != MotionEvent.ACTION_UP) return;
        tracker.computeCurrentVelocity(1000, config.getScaledMaximumFlingVelocity());
        int vx = overflowX > 0 ? Math.round(tracker.getXVelocity()) : 0;
        int vy = overflowY > 0 ? Math.round(tracker.getYVelocity()) : 0;
        stop();
        if (Math.hypot(event.getX() - downX, event.getY() - downY) < config.getScaledTouchSlop()
                || Math.hypot(vx, vy) < config.getScaledMinimumFlingVelocity()) return;
        scroller.fling(Math.round(x), Math.round(y), vx, vy,
                -Math.max(0, Math.round(overflowX)), 0, -Math.max(0, Math.round(overflowY)), 0);
        view.postOnAnimation(this);
    }

    @Override public void run() {
        if (!view.isShown() || !scroller.computeScrollOffset()) return;
        position.set(scroller.getCurrX(), scroller.getCurrY());
        if (!scroller.isFinished()) view.postOnAnimation(this);
    }
}
