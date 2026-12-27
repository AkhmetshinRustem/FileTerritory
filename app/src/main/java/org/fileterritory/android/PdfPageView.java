package org.fileterritory.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.widget.ImageView;
import java.util.function.IntConsumer;

final class PdfPageView extends ImageView {
    private final Matrix transform = new Matrix();
    private final TwoFingerGesture scaleGesture = new TwoFingerGesture();
    private final GestureDetector navigation;
    private final IntConsumer turnPage;
    private final int swipeDistance;
    private float zoom = 1, left, top, imageWidth, imageHeight;
    private float startX, startY, startLeft, startImageWidth;
    private int rotation;
    private Bitmap bitmap;
    private boolean multiTouch;
    private final PanMomentum momentum = new PanMomentum(this, (x, y) -> {
        left = x;
        top = y;
        redraw();
    });

    PdfPageView(Context context, IntConsumer turnPage) {
        super(context);
        this.turnPage = turnPage;
        swipeDistance = UiControls.dp(context, PageGestures.SWIPE_DISTANCE_DP);
        setScaleType(ScaleType.MATRIX);
        navigation = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent event) {
                int direction = PageGestures.tapDirection(event.getX(), getWidth());
                if (direction == 0) return performClick();
                momentum.stop();
                turnPage.accept(direction);
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent event) {
                zoomTo(zoom > 1 ? 1 : 2.5f, event.getX(), event.getY());
                return true;
            }
            @Override public boolean onScroll(MotionEvent start, MotionEvent now, float x, float y) {
                if (zoom == 1) return false;
                left -= x;
                top -= y;
                redraw();
                return true;
            }
        });
        navigation.setIsLongpressEnabled(false);
    }

    void show(Bitmap replacement) {
        momentum.stop();
        bitmap = replacement;
        rotation = 0;
        zoom = 1;
        setImageBitmap(replacement);
        redraw();
    }

    void zoomBy(float amount) { zoomTo(zoom * amount, getWidth() / 2f, getHeight() / 2f); }
    void rotatePage() { momentum.stop(); rotation = (rotation + 90) % 360; zoom = 1; redraw(); }

    private void zoomTo(float factor, float x, float y) {
        momentum.stop();
        move(factor / zoom, x, y, x, y);
    }

    private void move(float factor, float fromX, float fromY, float toX, float toY) {
        float newZoom = Math.max(1, Math.min(ZoomImageView.MAX_ZOOM, zoom * factor));
        float ratio = newZoom / zoom;
        left = toX - (fromX - left) * ratio;
        top = toY - (fromY - top) * ratio;
        zoom = newZoom;
        redraw();
    }

    private void redraw() {
        if (bitmap == null || getWidth() < 1 || getHeight() < 1) return;
        boolean quarterTurn = rotation % 180 != 0;
        int width = quarterTurn ? bitmap.getHeight() : bitmap.getWidth();
        int height = quarterTurn ? bitmap.getWidth() : bitmap.getHeight();
        float scale = Math.min(getWidth() / (float) width, getHeight() / (float) height) * zoom;
        float usedWidth = width * scale, usedHeight = height * scale;
        imageWidth = usedWidth;
        imageHeight = usedHeight;
        left = ZoomImageView.bound(left, usedWidth, getWidth());
        top = ZoomImageView.bound(top, usedHeight, getHeight());
        transform.setRotate(rotation);
        transform.postTranslate(rotation == 90 || rotation == 180 ? width : 0,
                rotation == 180 || rotation == 270 ? height : 0);
        transform.postScale(scale, scale);
        transform.postTranslate(left, top);
        setImageMatrix(transform);
    }

    @Override protected void onSizeChanged(int w, int h, int previousW, int previousH) {
        super.onSizeChanged(w, h, previousW, previousH);
        redraw();
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Confirmed taps call performClick through the detector.
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        momentum.track(event, left, top, imageWidth - getWidth(), imageHeight - getHeight());
        if (action == MotionEvent.ACTION_DOWN) {
            multiTouch = false;
            startX = event.getX();
            startY = event.getY();
            startLeft = left;
            startImageWidth = imageWidth;
        } else if (action == MotionEvent.ACTION_POINTER_DOWN && !multiTouch) {
            multiTouch = true;
            cancelNavigation(event);
        }
        if (scaleGesture.handle(event, this::move)) return true;
        if (action == MotionEvent.ACTION_UP) {
            int direction = PageGestures.swipeDirection(event.getX() - startX, event.getY() - startY, swipeDistance);
            if (direction != 0 && PageGestures.canTurnFromViewport(direction, startLeft, startImageWidth, getWidth())) {
                cancelNavigation(event);
                momentum.stop();
                turnPage.accept(direction);
                return true;
            }
        }
        navigation.onTouchEvent(event);
        return true;
    }

    private void cancelNavigation(MotionEvent event) {
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        navigation.onTouchEvent(cancel);
        cancel.recycle();
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    void addPanActions(android.view.accessibility.AccessibilityNodeInfo info) {
        ZoomImageView.addPanActions(info, left, top, imageWidth, imageHeight, getWidth(), getHeight());
    }

    boolean pan(int action) { return ZoomImageView.pan(action, getWidth(), getHeight(), this::move); }
}
