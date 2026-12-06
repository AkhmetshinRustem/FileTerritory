package org.fileterritory.android;

final class PageGestures {
    static final int TAP_SLOP_DP = 12;
    static final int SWIPE_DISTANCE_DP = 48;

    static int tapDirection(float x, int width) {
        if (width <= 0) return 0;
        if (x < width * .25f) return -1;
        return x >= width * .75f ? 1 : 0;
    }

    static int swipeDirection(float dx, float dy, float minimumDistance) {
        if (Math.abs(dx) <= Math.max(minimumDistance, Math.abs(dy))) return 0;
        return dx < 0 ? 1 : -1;
    }

    static boolean canTurnFromViewport(int direction, float left, float imageWidth, int viewportWidth) {
        return direction < 0 ? left >= -.5f : left + imageWidth <= viewportWidth + .5f;
    }

    private PageGestures() {}
}
