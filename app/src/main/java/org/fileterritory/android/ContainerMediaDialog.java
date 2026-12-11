package org.fileterritory.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.Configuration;
import android.view.KeyEvent;
import java.io.IOException;
import java.util.concurrent.ExecutorService;

final class ContainerMediaDialog {
    private final Activity activity;
    private final ContainerHeader.Session session;
    private final FatRoot.Entry entry;
    private final boolean video;
    private final ExecutorService worker;
    private Dialog dialog;
    private PlaybackScreen playback;

    ContainerMediaDialog(Activity activity, ContainerHeader.Session session, FatRoot.Entry entry, boolean video,
            ExecutorService worker) {
        this.activity = activity;
        this.session = session;
        this.entry = entry;
        this.video = video;
        this.worker = worker;
    }

    void show(Runnable closed) {
        dialog = MediaStage.privateDialog(activity);
        playback = new PlaybackScreen(activity, dialog.getWindow(), entry.name(), video, true, dialog::dismiss);
        playback.setFileSize(entry.size());
        dialog.setContentView(playback.stage);
        dialog.setOnKeyListener((dialog, key, event) -> key == KeyEvent.KEYCODE_BACK
                && event.getAction() == KeyEvent.ACTION_UP && playback.exitFullscreen());
        dialog.setOnDismissListener(d -> {
            playback.close();
            closed.run();
        });
        dialog.show();
        dialog.getWindow().setLayout(-1, -1);
        worker.execute(() -> {
            ContainerMediaSource source = null;
            try { source = new ContainerMediaSource(session, entry); } catch (IOException ignored) {}
            ContainerMediaSource opened = source;
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed() || !dialog.isShowing()) {
                    if (opened != null) opened.close();
                    return;
                }
                if (opened == null) playback.fail();
                else {
                    playback.open(opened);
                    worker.execute(() -> playback.readContainerMetadata(session, entry));
                }
            });
        });
    }

    void configurationChanged(Configuration configuration) {
        if (playback != null) playback.configurationChanged(configuration);
    }

    void pause() { if (playback != null) playback.pause(); }
    void dismiss() { if (dialog != null) dialog.dismiss(); }
}
