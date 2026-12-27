package org.fileterritory.android;

import android.content.Context;
import android.graphics.Matrix;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;

final class ZoomImageView extends ImageView {
    static final float MAX_ZOOM = 6;
    private final Matrix transform = new Matrix();
    private final TwoFingerGesture gesture = new TwoFingerGesture();
    private float zoom = 1, left, top, width, height;
    private float touchX, touchY;
    private final PanMomentum momentum = new PanMomentum(this, (x, y) -> {
        left = x;
        top = y;
        redraw();
    });

    void trackPan(MotionEvent event) {
        momentum.track(event, left, top, width - getWidth(), height - getHeight());
    }

    ZoomImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);
    }

    float zoom() { return zoom; }
    float leftEdge() { return left; }
    float imageWidth() { return width; }

    void reset() {
        momentum.stop();
        zoom = 1;
        redraw();
    }

    void zoomBy(float factor) {
        momentum.stop();
        float x = getWidth() / 2f, y = getHeight() / 2f;
        move(factor, x, y, x, y);
    }

    void move(float factor, float fromX, float fromY, float toX, float toY) {
        float next = Math.max(1, Math.min(MAX_ZOOM, zoom * factor));
        float ratio = next / zoom;
        left = toX - (fromX - left) * ratio;
        top = toY - (fromY - top) * ratio;
        zoom = next;
        redraw();
    }

    private void redraw() {
        var drawable = getDrawable();
        if (drawable == null || getWidth() == 0 || getHeight() == 0) return;
        int imageWidth = drawable.getIntrinsicWidth(), imageHeight = drawable.getIntrinsicHeight();
        if (imageWidth <= 0 || imageHeight <= 0) return;
        float scale = Math.min(getWidth() / (float) imageWidth, getHeight() / (float) imageHeight) * zoom;
        width = imageWidth * scale;
        height = imageHeight * scale;
        left = bound(left, width, getWidth());
        top = bound(top, height, getHeight());
        transform.setScale(scale, scale);
        transform.postTranslate(left, top);
        setImageMatrix(transform);
    }

    static float bound(float offset, float size, int viewport) {
        return size <= viewport ? (viewport - size) / 2 : Math.max(viewport - size, Math.min(0, offset));
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        redraw();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        trackPan(event);
        if (gesture.handle(event, this::move)) return true;
        float x = event.getX(), y = event.getY();
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) move(1, touchX, touchY, x, y);
        if (event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
        touchX = x;
        touchY = y;
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        addPanActions(info, left, top, width, height, getWidth(), getHeight());
        if (zoom < MAX_ZOOM) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                R.id.photo_zoom_in, getContext().getText(R.string.zoom_in)));
        if (zoom > 1) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                R.id.photo_zoom_out, getContext().getText(R.string.zoom_out)));
    }

    @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
        if (action == R.id.photo_zoom_in || action == R.id.photo_zoom_out) {
            zoomBy(action == R.id.photo_zoom_in ? 1.5f : 1 / 1.5f);
            return true;
        }
        return pan(action, getWidth(), getHeight(), this::move)
                || super.performAccessibilityAction(action, arguments);
    }

    static void addPanActions(AccessibilityNodeInfo info, float left, float top, float width, float height,
            int viewportWidth, int viewportHeight) {
        if (left < -.5f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT);
        if (left + width > viewportWidth + .5f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT);
        if (top < -.5f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP);
        if (top + height > viewportHeight + .5f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN);
    }

    void addPanActions(AccessibilityNodeInfo info) {
        addPanActions(info, left, top, width, height, getWidth(), getHeight());
    }

    static boolean pan(int action, int width, int height, TwoFingerGesture.Transform move) {
        float dx = 0, dy = 0;
        if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.getId()) dx = width / 2f;
        else if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.getId()) dx = -width / 2f;
        else if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.getId()) dy = height / 2f;
        else if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.getId()) dy = -height / 2f;
        else return false;
        move.move(1, 0, 0, dx, dy);
        return true;
    }
}
