package org.fileterritory.android;

record PlaybackRange(int start, int end) {
    static PlaybackRange within(int start, int end, int duration) {
        return start >= 0 && end <= duration && (long) end - start >= 1000
                ? new PlaybackRange(start, end) : null;
    }

    boolean contains(int position) { return position >= start && position < end; }

    long checkAfter(int position, float speed) {
        float rate = Float.isFinite(speed) && speed > 0 ? speed : 1f;
        return Math.max(25, Math.min(200, Math.round((end - (long) position) / rate)));
    }
}
