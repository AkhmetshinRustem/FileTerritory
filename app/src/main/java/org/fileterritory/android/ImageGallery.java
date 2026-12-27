package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class ImageGallery implements AutoCloseable {
    interface Decode { Decoded load() throws Exception; }
    record Decoded(Drawable image, int width, int height, String mime) {}
    record Photo(String title, long size, long modified, Decode decode) {}

    final MediaStage stage;
    private final Activity activity;
    private final List<Photo> photos;
    private final ZoomImageView image;
    private final TextView status;
    private final Button info, back;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final HashMap<Integer, Decoded> neighbors = new HashMap<>();
    private Decoded displayedPhoto;
    private int index, displayedIndex = -1;
    private volatile int generation;
    private int direction = 1;
    private float touchX, touchY, lastX, lastY, startLeft, startWidth;
    private boolean closed, paused;
    private AlertDialog information;

    ImageGallery(Activity activity, Window window, List<Photo> photos, int index, Runnable close) {
        this.activity = activity;
        this.photos = photos;
        this.index = index;
        stage = new MediaStage(activity, window, close);
        stage.showControls(false);
        image = new ZoomImageView(activity);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        stage.content.addView(image, new FrameLayout.LayoutParams(-1, -1));
        status = new TextView(activity);
        status.setTextColor(Color.WHITE);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stage.content.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        info = photoButton("info", R.string.photo_info, Gravity.START, this::showInfo);
        back = photoButton("‹", R.string.photo_back, Gravity.END, close);
        showControls(!activity.getSharedPreferences("settings", 0).getBoolean("photo_hide_controls", true));
        stage.content.setContentDescription(activity.getString(R.string.media_controls));
        stage.content.setOnClickListener(view -> showControls(info.getVisibility() != View.VISIBLE));
        stage.content.setFocusable(true);
        addAccessibleNavigation();

        var scaling = new TwoFingerGesture();
        stage.content.setOnTouchListener((view, event) -> {
            image.trackPan(event);
            if (scaling.handle(event, image::move)) return true;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                touchX = lastX = event.getX();
                touchY = lastY = event.getY();
                startLeft = image.leftEdge();
                startWidth = image.imageWidth();
            } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && image.zoom() > 1) {
                image.move(1, lastX, lastY, event.getX(), event.getY());
                lastX = event.getX();
                lastY = event.getY();
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                float dx = event.getX() - touchX;
                float dy = event.getY() - touchY;
                int swipe = PageGestures.swipeDirection(dx, dy, UiControls.dp(activity, PageGestures.SWIPE_DISTANCE_DP));
                if (swipe != 0 && PageGestures.canTurnFromViewport(swipe, startLeft, startWidth, view.getWidth())) {
                    move(swipe);
                } else {
                    int slop = UiControls.dp(activity, PageGestures.TAP_SLOP_DP);
                    if (Math.abs(dx) < slop && Math.abs(dy) < slop) {
                        int direction = PageGestures.tapDirection(touchX, view.getWidth());
                        if (direction == 0) view.performClick();
                        else move(direction);
                    }
                }
            }
            return true;
        });
        loadPhoto();
    }

    private Button photoButton(String glyph, int label, int side, Runnable action) {
        Button button = UiControls.icon(activity, glyph, label, Color.WHITE, 0xB0000000, action);
        int extent = UiControls.dp(activity, 48);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(extent, extent, Gravity.BOTTOM | side);
        int inset = UiControls.dp(activity, 8);
        params.setMargins(inset, 0, inset, inset);
        stage.content.addView(button, params);
        return button;
    }

    private void showControls(boolean visible) {
        info.setVisibility(visible ? View.VISIBLE : View.GONE);
        back.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    void fullscreen() { stage.immersive(true); }

    private boolean move(int offset) { return navigate(index + offset); }

    private boolean navigate(int next) {
        if (next < 0 || next >= photos.size() || next == index) return false;
        direction = Integer.signum(next - index);
        index = next;
        loadPhoto();
        return true;
    }

    private void addAccessibleNavigation() {
        stage.content.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo node) {
                super.onInitializeAccessibilityNodeInfo(view, node);
                node.setScrollable(photos.size() > 1);
                if (index > 0) add(node, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, R.string.media_previous_photo);
                if (index + 1 < photos.size()) add(node, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, R.string.media_next_photo);
                if (image.zoom() > 1) add(node, R.id.photo_zoom_out, R.string.zoom_out);
                if (image.zoom() < ZoomImageView.MAX_ZOOM) add(node, R.id.photo_zoom_in, R.string.zoom_in);
                image.addPanActions(node);
                add(node, R.id.photo_details, R.string.photo_info);
            }

            private void add(AccessibilityNodeInfo node, int id, int label) {
                node.addAction(new AccessibilityNodeInfo.AccessibilityAction(id, activity.getString(label)));
            }

            @Override public boolean performAccessibilityAction(View view, int action, Bundle arguments) {
                if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return move(-1);
                if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return move(1);
                if (action == R.id.photo_zoom_out) { image.zoomBy(1 / 1.5f); return true; }
                if (action == R.id.photo_zoom_in) { image.zoomBy(1.5f); return true; }
                if (action == R.id.photo_details) { showInfo(); return true; }
                return ZoomImageView.pan(action, image.getWidth(), image.getHeight(), image::move)
                        || super.performAccessibilityAction(view, action, arguments);
            }
        });
    }

    private void showInfo() {
        if (closed || paused || information != null) return;
        int shown = displayedIndex >= 0 ? displayedIndex : index;
        Photo photo = photos.get(shown);
        String title = photo.title() == null ? activity.getString(R.string.property_file) : photo.title();
        String decodedMime = displayedPhoto == null ? null : displayedPhoto.mime();
        var details = new ItemProperties(activity, title, false, decodedMime == null ? FileTypes.mime(title, null) : decodedMime);
        details.fileSize(photo.size());
        if (photo.modified() > 0) details.modified(photo.modified());
        if (displayedPhoto != null && displayedPhoto.width() > 0 && displayedPhoto.height() > 0) {
            details.add(R.string.property_dimensions, activity.getString(R.string.photo_dimensions,
                    displayedPhoto.width(), displayedPhoto.height()));
        }
        if (photos.size() > 1) details.add(R.string.photo_info,
                activity.getString(R.string.media_photo_position, shown + 1, photos.size()));
        AlertDialog.Builder builder = details.dialog().setPositiveButton(R.string.close, null);
        if (photos.size() > 1) builder.setNeutralButton(R.string.media_photo_jump, (dialog, which) -> jumpDialog());
        showPrivate(builder);
    }

    private void jumpDialog() {
        EditText number = new EditText(activity);
        number.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        number.setHint(activity.getString(R.string.media_photo_range, photos.size()));
        number.setSaveEnabled(false);
        number.setText(String.format(java.util.Locale.ROOT, "%d", index + 1));
        number.selectAll();
        var dialog = showPrivate(new CaptureProtection.DialogBuilder(activity).setTitle(R.string.media_photo_jump).setView(number)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int requested;
            try { requested = Integer.parseInt(number.getText().toString().trim()); }
            catch (NumberFormatException invalid) { requested = 0; }
            if (requested < 1 || requested > photos.size()) {
                number.setError(activity.getString(R.string.media_photo_range, photos.size()));
                return;
            }
            navigate(requested - 1);
            dialog.dismiss();
        });
    }

    private AlertDialog showPrivate(AlertDialog.Builder builder) {
        AlertDialog dialog = builder.create();
        information = dialog;
        dialog.setOnDismissListener(dismissed -> { if (information == dialog) information = null; });
        dialog.show();
        return dialog;
    }

    private void loadPhoto() {
        int token = ++generation;
        worker.getQueue().clear();
        if (closed || paused) return;
        if (displayedIndex == index) {
            status.setVisibility(View.GONE);
            preload(token, direction);
            return;
        }
        Decoded cached = neighbors.remove(index);
        if (cached != null) {
            display(index, cached);
            preload(token, direction);
            return;
        }
        if (displayedPhoto == null) {
            status.setText(R.string.loading);
            status.setVisibility(View.VISIBLE);
        }
        int target = index;
        decode(target, token, loaded -> {
            if (loaded != null) {
                display(target, loaded);
                preload(token, direction);
            } else if (displayedPhoto == null) {
                status.setText(R.string.media_error);
                status.setVisibility(View.VISIBLE);
            } else {
                Toast.makeText(activity, R.string.media_error, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void display(int target, Decoded loaded) {
        if (displayedPhoto != null && Math.abs(displayedIndex - target) == 1) {
            neighbors.put(displayedIndex, displayedPhoto);
        }
        neighbors.keySet().removeIf(candidate -> Math.abs(candidate - target) != 1);
        displayedPhoto = loaded;
        displayedIndex = target;
        image.setImageDrawable(loaded.image());
        image.reset();
        status.setVisibility(View.GONE);
        stage.content.setContentDescription(activity.getString(R.string.media_photo_controls, photos.get(target).title()));
    }

    private void preload(int token, int side) {
        int target = displayedIndex + side;
        boolean available = target >= 0 && target < photos.size() && !neighbors.containsKey(target);
        if (available) {
            decode(target, token, loaded -> {
                if (loaded != null) neighbors.put(target, loaded);
                if (side == direction) preload(token, -side);
            });
        } else if (side == direction) {
            preload(token, -side);
        }
    }

    private void decode(int target, int token, java.util.function.Consumer<Decoded> result) {
        worker.execute(() -> {
            if (generation != token) return;
            Decoded loaded = null;
            try { loaded = photos.get(target).decode().load(); } catch (Exception ignored) {}
            Decoded decoded = loaded;
            activity.runOnUiThread(() -> {
                if (generation == token && !closed && !paused) result.accept(decoded);
            });
        });
    }

    void pause() {
        paused = true;
        generation++;
        worker.getQueue().clear();
        neighbors.clear();
        displayedPhoto = null;
        displayedIndex = -1;
        image.setImageDrawable(null);
        status.setVisibility(View.GONE);
        if (information != null) information.dismiss();
    }

    void resume() {
        if (!paused || closed) return;
        paused = false;
        loadPhoto();
    }

    @Override public void close() {
        closed = true;
        pause();
        worker.shutdownNow();
    }
}
