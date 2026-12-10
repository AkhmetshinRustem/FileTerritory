package org.fileterritory.android;

import android.view.MotionEvent;

final class TwoFingerGesture {
    interface Transform { void move(float scale, float fromX, float fromY, float toX, float toY); }

    private float x, y, span;
    private boolean active, tracking;

    boolean handle(MotionEvent event, Transform transform) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) active = tracking = false;
        if (action == MotionEvent.ACTION_POINTER_DOWN) active = true;
        if (action != MotionEvent.ACTION_MOVE) tracking = false;
        if (event.getPointerCount() >= 2 && (action == MotionEvent.ACTION_MOVE
                || action == MotionEvent.ACTION_POINTER_DOWN)) {
            float nextX = (event.getX(0) + event.getX(1)) / 2;
            float nextY = (event.getY(0) + event.getY(1)) / 2;
            float nextSpan = (float) Math.hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1));
            if (tracking) transform.move(span >= 1 && nextSpan >= 1 ? nextSpan / span : 1,
                    x, y, nextX, nextY);
            x = nextX;
            y = nextY;
            span = nextSpan;
            tracking = true;
        }
        return active;
    }
}
