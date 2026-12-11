package org.fileterritory.android;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import java.util.ArrayList;
import java.util.List;

public final class MediaViewerActivity extends Activity {
    record ImageFile(Uri uri, String name, long size, long modified) {}
    private record PendingGallery(Uri selected, List<ImageFile> files) {}
    private static PendingGallery pendingGallery;
    private ImageGallery photos;
    private PlaybackScreen playback;

    static void openGallery(Activity activity, ImageFile current, List<ImageFile> files, String mime) {
        pendingGallery = new PendingGallery(current.uri(), List.copyOf(files));
        Intent intent = new Intent(activity, MediaViewerActivity.class).setDataAndType(current.uri(), mime)
                .putExtra("name", current.name()).putExtra("size", current.size()).putExtra("modified", current.modified());
        try {
            activity.startActivity(intent);
        } catch (RuntimeException failure) {
            pendingGallery = null;
            throw failure;
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Uri uri = getIntent().getData();
        String mime = getIntent().getType();
        if (uri == null || mime == null) { finish(); return; }
        String name = getIntent().getStringExtra("name");
        if (mime.startsWith("image/")) {
            PendingGallery request = pendingGallery;
            pendingGallery = null;
            List<ImageFile> files = request != null && uri.equals(request.selected()) ? request.files() : List.of();
            ArrayList<ImageGallery.Photo> items = new ArrayList<>();
            int index = -1;
            for (ImageFile file : files) {
                if (uri.equals(file.uri())) index = items.size();
                items.add(new ImageGallery.Photo(file.name(), file.size(), file.modified(), () -> load(file.uri())));
            }
            if (index < 0) {
                index = items.size();
                items.add(new ImageGallery.Photo(name, getIntent().getLongExtra("size", -1),
                        getIntent().getLongExtra("modified", -1), () -> load(uri)));
            }
            photos = new ImageGallery(this, getWindow(), items, index, this::finish);
            setContentView(photos.stage);
            photos.fullscreen();
        } else {
            playback = new PlaybackScreen(this, getWindow(), name, mime.startsWith("video/"), false, this::finish);
            setContentView(playback.stage);
            playback.open(uri);
        }
    }

    private ImageGallery.Decoded load(Uri uri) throws java.io.IOException {
        int[] dimensions = new int[2];
        String[] mime = new String[1];
        var drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(getContentResolver(), uri),
                (decoder, info, source) -> {
                    dimensions[0] = info.getSize().getWidth();
                    dimensions[1] = info.getSize().getHeight();
                    mime[0] = info.getMimeType();
                    int edge = Math.max(dimensions[0], dimensions[1]);
                    if (edge > 2560) decoder.setTargetSampleSize(1 + (edge - 1) / 2560);
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
        return new ImageGallery.Decoded(drawable, dimensions[0], dimensions[1], mime[0]);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (playback != null) playback.configurationChanged(configuration);
        if (photos != null) photos.stage.requestApplyInsets();
    }

    @Override public void onBackPressed() {
        if (playback != null && playback.exitFullscreen()) return;
        super.onBackPressed();
    }

    @Override protected void onStop() {
        if (playback != null) playback.pause();
        if (photos != null) photos.pause();
        super.onStop();
    }

    @Override protected void onStart() {
        super.onStart();
        if (photos != null) photos.resume();
    }

    @Override protected void onDestroy() {
        if (playback != null) playback.close();
        if (photos != null) photos.close();
        super.onDestroy();
    }
}
