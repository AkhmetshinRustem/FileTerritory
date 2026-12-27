package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.Configuration;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;

final class PlaybackScreen implements AutoCloseable {
    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f,
            2.25f, 2.5f, 2.75f, 3f, 3.25f, 3.5f, 3.75f, 4f};
    private interface Input { void configure(MediaPlayer player) throws IOException; }
    private final Activity activity;
    private final boolean video;
    private final String fileName;
    private Uri fileUri;
    private long fileSize = -1;
    private String mediaTitle, artistName, albumName, bitrate;
    private final boolean rotateFullscreen;
    private final AudioManager audio;
    private final AudioAttributes attributes;
    private final AudioFocusRequest focus;
    final MediaStage stage;
    private final TextView status;
    private TextView trackTitle, trackDetails;
    private android.widget.ImageView trackCover;
    private final PlaybackTimeline timeline;
    private final Button play, back, forward, fullscreen, playbackOptions, repeatButton;
    private final VideoSurface surface;
    private MediaPlayer player;
    private ContainerMediaSource containerSource;
    private SurfaceHolder output;
    private boolean ready, playing, focused, closed;
    private boolean autoStartPending;
    private boolean repeat, muted;
    private boolean fillVideo;
    private float appliedSpeed = 1f;
    private float nextSpeed = Float.NaN;
    private final Handler loopHandler = new Handler(Looper.getMainLooper());
    private final Runnable checkLoop = this::checkLoop;
    private PlaybackRange loop;
    private boolean seeking, restartAfterSeek;
    private int orientation;

    PlaybackScreen(Activity activity, Window window, String title, boolean video, boolean secure, Runnable close) {
        this.activity = activity;
        this.video = video;
        fileName = title == null ? activity.getString(R.string.property_file) : title;
        var settings = activity.getSharedPreferences("settings", 0);
        autoStartPending = settings.getBoolean(video ? "video_autoplay" : "audio_autoplay", true);
        repeat = video && settings.getBoolean("video_repeat", true);
        rotateFullscreen = settings.getBoolean("video_rotate_fullscreen", true);
        float defaultSpeed = settings.getFloat("playback_default_speed", 1f);
        if (defaultSpeed >= 0.5f && defaultSpeed <= 4f && defaultSpeed != 1f) nextSpeed = defaultSpeed;
        orientation = activity.getResources().getConfiguration().orientation;
        audio = activity.getSystemService(AudioManager.class);
        attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(video ? AudioAttributes.CONTENT_TYPE_MOVIE : AudioAttributes.CONTENT_TYPE_MUSIC).build();
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(change -> { if (change < 0) pause(); }).build();
        stage = new MediaStage(activity, window, close);
        stage.showControls(!video || !settings.getBoolean("video_hide_controls", true));
        stage.title.setText(title);
        fullscreen = video ? stage.control("⛶", R.string.media_fullscreen, () -> setFullscreen(!stage.isImmersive())) : null;
        if (fullscreen != null) stage.header.addView(fullscreen);
        playbackOptions = stage.control("⋮", R.string.media_playback_options, this::showOptions);
        stage.header.addView(playbackOptions);
        stage.header.addView(stage.control("info", R.string.properties, this::showProperties));
        status = new TextView(activity);
        status.setTextColor(Color.WHITE);
        status.setGravity(Gravity.CENTER);
        status.setText(R.string.loading);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (video) {
            surface = new VideoSurface(activity);

            surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            stage.content.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            surface.getHolder().addCallback(new SurfaceHolder.Callback() {
                @Override public void surfaceCreated(SurfaceHolder holder) {
                    output = holder;
                    if (player != null) {
                        player.setDisplay(holder);
                        if (ready) applyVideoScale();
                    }
                    updateButtons();
                    autoStart();
                }
                @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}
                @Override public void surfaceDestroyed(SurfaceHolder holder) {
                    output = null;
                    if (player != null) player.setDisplay(null);
                    updateButtons();
                }
            });
            stage.content.setContentDescription(activity.getString(R.string.media_controls));
            stage.content.setOnClickListener(view -> stage.toggleControls());
            installVideoGestures();
        } else {
            surface = null;
            status.setTextSize(19);
            var palette = Appearance.palette(activity);
            var card = UiControls.column(activity, 440);
            card.setOrientation(LinearLayout.VERTICAL);
            int padding = UiControls.dp(activity, 22);
            card.setPadding(padding, padding, padding, padding);
            card.setBackground(Appearance.card(activity, palette, Appearance.effects(activity)));
            trackCover = new android.widget.ImageView(activity);
            trackCover.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            trackCover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            var coverLayout = new LinearLayout.LayoutParams(-1, UiControls.dp(activity, 124));
            coverLayout.bottomMargin = UiControls.dp(activity, 12);
            card.addView(trackCover, coverLayout);
            trackCover.setVisibility(View.GONE);
            trackTitle = new TextView(activity);
            trackTitle.setText(title);
            trackTitle.setTextSize(24);
            trackTitle.setTextColor(palette.foreground());
            trackTitle.setAccessibilityHeading(true);
            card.addView(trackTitle);
            trackDetails = new TextView(activity);
            trackDetails.setTextColor(palette.muted());
            trackDetails.setTextSize(16);
            card.addView(trackDetails);
            var position = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
            position.setMargins(padding, padding, padding, padding);
            stage.content.addView(card, position);
            card.setVisibility(View.INVISIBLE);
        }
        stage.getViewTreeObserver().addOnWindowFocusChangeListener(hasFocus -> {
            if (hasFocus) autoStart();
        });
        stage.content.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        timeline = new PlaybackTimeline(activity, Color.WHITE,
                () -> ready ? player.getCurrentPosition() : 0, this::seek, this::choosePosition);
        LinearLayout controls = new LinearLayout(activity);
        controls.setGravity(Gravity.CENTER);
        back = stage.control("−10", R.string.media_back, () -> skip(-10_000));
        play = stage.control("▶", R.string.media_play, this::toggle);
        forward = stage.control("+10", R.string.media_forward, () -> skip(10_000));
        if (!video) {
            back.setMinimumWidth(UiControls.dp(activity, 66));
            forward.setMinimumWidth(UiControls.dp(activity, 66));
            play.setMinimumWidth(UiControls.dp(activity, 76));
            play.setMinimumHeight(UiControls.dp(activity, 64));
        }
        controls.addView(back);
        controls.addView(play);
        controls.addView(forward);
        repeatButton = video ? stage.control("repeat_one", R.string.media_repeat_enable, this::toggleRepeat) : null;
        if (repeatButton != null) controls.addView(repeatButton);
        addControlStrip(controls);
        updateButtons();
    }

    private void addControlStrip(LinearLayout controls) {
        LinearLayout strip = new LinearLayout(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                float fontScale = getResources().getConfiguration().fontScale;
                int threshold = UiControls.dp(activity, Math.round(360 + 100 * fontScale));
                boolean wide = MeasureSpec.getSize(widthSpec) >= threshold;
                int layout = wide ? HORIZONTAL : VERTICAL;
                if (getOrientation() != layout) {
                    setOrientation(layout);
                    controls.setLayoutParams(new LayoutParams(wide ? -2 : -1, -2));
                    timeline.setLayoutParams(wide ? new LayoutParams(0, -2, 1) : new LayoutParams(-1, -2));
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        strip.setOrientation(LinearLayout.VERTICAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.addView(controls, new LinearLayout.LayoutParams(-1, -2));
        strip.addView(timeline, new LinearLayout.LayoutParams(-1, -2));
        stage.footer.addView(strip, new LinearLayout.LayoutParams(-1, -2));
    }

    private void installVideoGestures() {
        ScaleGestureDetector pinch = new ScaleGestureDetector(activity,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    private float originalSpan;

                    @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                        originalSpan = detector.getCurrentSpan();
                        return ready && originalSpan > 0;
                    }

                    @Override public boolean onScale(ScaleGestureDetector detector) {
                        float ratio = detector.getCurrentSpan() / originalSpan;
                        if (ratio >= 1.12f) setVideoFill(true);
                        if (ratio <= 0.88f) setVideoFill(false);
                        return true;
                    }
                });
        pinch.setQuickScaleEnabled(false);
        pinch.setStylusScaleEnabled(false);
        GestureDetector taps = new GestureDetector(activity, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent event) { return true; }
        });
        stage.content.setOnTouchListener(new View.OnTouchListener() {
            private boolean multiple;

            @Override public boolean onTouch(View view, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) multiple = false;
                if (!multiple && action == MotionEvent.ACTION_POINTER_DOWN) {
                    multiple = true;
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    taps.onTouchEvent(cancel);
                    cancel.recycle();
                }
                pinch.onTouchEvent(event);
                if (!multiple && taps.onTouchEvent(event) && action == MotionEvent.ACTION_UP) view.performClick();
                return true;
            }
        });
    }

    private void setVideoFill(boolean fill) {
        if (!ready || !video || fillVideo == fill) return;
        fillVideo = fill;
        surface.setFill(fill);
        try {
            applyVideoScale();
        } catch (IllegalStateException unavailable) {
            fail();
        }
    }

    private void applyVideoScale() {
        player.setVideoScalingMode(fillVideo
                ? MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                : MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT);
    }

    void open(Uri uri) {
        fileUri = uri;
        if (RemoteDocumentsProvider.isRemote(uri)) {
            new Thread(() -> {
                try {
                    var source = activity.getContentResolver().openAssetFileDescriptor(uri, "r");
                    if (source == null) throw new IOException("Media source unavailable");
                    if (!video) {
                        try (var reader = new android.media.MediaMetadataRetriever()) {
                            if (source.getLength() < 0) reader.setDataSource(source.getFileDescriptor());
                            else reader.setDataSource(source.getFileDescriptor(), source.getStartOffset(), source.getLength());
                            showMetadata(reader);
                        } catch (IOException | RuntimeException ignored) {}
                    }
                    activity.runOnUiThread(() -> {
                        try (source) { open(player -> player.setDataSource(source)); }
                        catch (IOException failure) { if (!closed) fail(); }
                    });
                } catch (IOException | RuntimeException failure) {
                    activity.runOnUiThread(() -> { if (!closed) fail(); });
                }
            }, "network-media").start();
            return;
        }
        new Thread(() -> {
            try (var reader = new android.media.MediaMetadataRetriever()) {
                reader.setDataSource(activity, uri);
                showMetadata(reader);
            } catch (IOException | RuntimeException ignored) {}
        }, "track-metadata").start();
        open(player -> {
            if (!"content".equals(uri.getScheme())) {
                player.setDataSource(activity, uri);
                return;
            }
            try (var source = activity.getContentResolver().openAssetFileDescriptor(uri, "r")) {
                if (source == null) throw new IOException("Media source unavailable");
                player.setDataSource(source);
            }
        });
    }

    private void showMetadata(android.media.MediaMetadataRetriever reader) {
        String title = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE);
        String artist = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST);
        String album = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM);
        String mediaRate = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE);
        byte[] picture = video ? null : reader.getEmbeddedPicture();
        android.graphics.Bitmap cover = null;
        if (picture != null && picture.length <= 8_000_000) {
            var options = new android.graphics.BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(picture, 0, picture.length, options);
            options.inJustDecodeBounds = false;
            options.inSampleSize = Math.max(1, Math.max(options.outWidth, options.outHeight) / 384);
            cover = android.graphics.BitmapFactory.decodeByteArray(picture, 0, picture.length, options);
        }
        var artwork = cover;
        activity.runOnUiThread(() -> {
            if (closed) { if (artwork != null) artwork.recycle(); return; }
            mediaTitle = title;
            artistName = artist;
            albumName = album;
            bitrate = mediaRate;
            if (video) return;
            if (artwork != null) { trackCover.setImageBitmap(artwork); trackCover.setVisibility(View.VISIBLE); }
            if (title != null && !title.isBlank()) trackTitle.setText(title);
            var info = new java.util.ArrayList<String>();
            if (artist != null && !artist.isBlank()) info.add(artist);
            if (album != null && !album.isBlank()) info.add(album);
            trackDetails.setText(android.text.TextUtils.join("\n", info));
        });
    }

    void setFileSize(long size) { fileSize = size; }

    private void showProperties() {
        if (closed) return;
        int duration = ready ? player.getDuration() : 0;
        int width = ready && video ? player.getVideoWidth() : 0;
        int height = ready && video ? player.getVideoHeight() : 0;
        ItemProperties.showFile(activity, fileUri, fileName, info -> {
            info.fileSize(fileSize);
            if (duration > 0) info.add(R.string.property_duration, PlaybackTimeline.format(duration));
            if (width > 0 && height > 0) info.add(R.string.property_dimensions,
                    activity.getString(R.string.photo_dimensions, width, height));
            info.addIfPresent(R.string.property_title, mediaTitle);
            info.addIfPresent(R.string.property_artist, artistName);
            info.addIfPresent(R.string.property_album, albumName);
            if (bitrate != null) {
                try {
                    long kbps = Math.round(Long.parseLong(bitrate) / 1000d);
                    if (kbps > 0) info.add(R.string.converter_bitrate, activity.getString(R.string.converter_kbps, kbps));
                } catch (NumberFormatException ignored) { /* Optional metadata. */ }
            }
        });
    }

    void readContainerMetadata(ContainerHeader.Session session, FatRoot.Entry entry) {
        try (var source = new ContainerMediaSource(session, entry);
                var reader = new android.media.MediaMetadataRetriever()) {
            reader.setDataSource(source);
            showMetadata(reader);
        } catch (IOException | RuntimeException ignored) { /* Optional metadata. */ }
    }

    void open(ContainerMediaSource source) {
        if (closed) { source.close(); return; }
        containerSource = source;
        open(player -> player.setDataSource(source));
    }

    private void open(Input input) {
        if (closed) return;
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(attributes);
            if (video) {
                if (output != null) player.setDisplay(output);
                player.setScreenOnWhilePlaying(true);
                player.setOnVideoSizeChangedListener((p, width, height) -> surface.setVideoSize(width, height));
            }
            player.setOnPreparedListener(prepared -> {
                if (prepared != player) return;
                try { prepared.setLooping(repeat); }
                catch (IllegalStateException unavailable) { fail(); return; }
                ready = true;
                if (trackTitle != null) ((View) trackTitle.getParent()).setVisibility(View.VISIBLE);
                status.setVisibility(View.GONE);
                if (video) {
                    surface.setVideoSize(prepared.getVideoWidth(), prepared.getVideoHeight());
                    applyVideoScale();
                }
                timeline.configure(prepared.getDuration());
                updateButtons();
                autoStart();
            });
            player.setOnSeekCompleteListener(seeked -> {
                if (seeked != player) return;
                seeking = false;
                if (restartAfterSeek && playing) {
                    try { player.start(); } catch (IllegalStateException failure) { fail(); return; }
                }
                restartAfterSeek = false;
                timeline.refresh();
                scheduleLoop();
            });
            player.setOnCompletionListener(ended -> {
                if (ended != player) return;
                if (loop != null && playing) {
                    restartAfterSeek = true;
                    seek(loop.start());
                    return;
                }
                playing = false;
                pause();
            });
            player.setOnInfoListener((source, what, extra) -> {
                if (closed || source != player) return false;
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    status.setText(R.string.loading);
                    status.setVisibility(View.VISIBLE);
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                    status.setVisibility(View.GONE);
                }
                return false;
            });
            player.setOnErrorListener((failed, what, extra) -> { fail(); return true; });
            input.configure(player);
            player.prepareAsync();
        } catch (IOException | RuntimeException failure) {
            fail();
        }
    }

    void fail() {
        releasePlayer();
        status.setText(R.string.media_error);
        status.setVisibility(View.VISIBLE);
        stage.showControls(true);
    }

    void configurationChanged(Configuration change) {
        if (video && orientation != change.orientation) {
            if (rotateFullscreen && change.orientation == Configuration.ORIENTATION_LANDSCAPE && playing) setFullscreen(true);
            else if (rotateFullscreen && change.orientation == Configuration.ORIENTATION_PORTRAIT && stage.isImmersive()) setFullscreen(false);
        }
        orientation = change.orientation;
        stage.requestApplyInsets();
    }

    boolean exitFullscreen() {
        if (!stage.isImmersive()) return false;
        setFullscreen(false);
        return true;
    }

    private void setFullscreen(boolean full) {
        if (!video) return;
        stage.immersive(full);
        UiControls.setIcon(fullscreen, full ? "↙" : "⛶", Color.WHITE);
        int label = full ? R.string.media_exit_fullscreen : R.string.media_fullscreen;
        fullscreen.setContentDescription(activity.getString(label));
        fullscreen.setTooltipText(activity.getString(label));
        stage.showControls(!full);
    }

    private void autoStart() {
        if (autoStartPending && ready && (!video || output != null) && stage.hasWindowFocus()) toggle();
    }

    private void updateButtons() {
        boolean enabled = ready && (!video || output != null);
        play.setEnabled(enabled);
        back.setEnabled(enabled);
        forward.setEnabled(enabled);
        playbackOptions.setEnabled(ready);
        UiControls.setIcon(play, playing ? "⏸" : "▶", Color.WHITE);
        int label = playing ? R.string.media_pause : R.string.media_play;
        play.setContentDescription(activity.getString(label));
        play.setTooltipText(activity.getString(label));
        if (repeatButton != null) {
            repeatButton.setEnabled(ready);
            repeatButton.setSelected(repeat);
            repeatButton.setAlpha(repeat ? 1f : .65f);
            UiControls.describe(repeatButton, activity.getString(repeat ? R.string.media_repeat_disable : R.string.media_repeat_enable));
        }
    }

    private void toggleRepeat() {
        if (!ready) return;
        try {
            player.setLooping(!repeat);
            repeat = !repeat;
            loop = null;
            scheduleLoop();
            updateButtons();
        } catch (IllegalStateException unavailable) { fail(); }
    }

    private void toggle() {
        if (!ready) return;
        autoStartPending = false;
        if (playing) { pause(); return; }
        try {
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                stage.showControls(true);
                return;
            }
            focused = true;
            player.start();
            playing = true;
            if (Float.isFinite(nextSpeed)) applySpeed(nextSpeed);
            else appliedSpeed = reportedSpeed();
            timeline.start();
            scheduleLoop();
            updateButtons();
        } catch (RuntimeException failure) { fail(); }
    }

    private void showOptions() {
        if (!ready) return;
        String speed = Float.isFinite(nextSpeed) ? activity.getString(R.string.media_speed_pending, speedLabel(nextSpeed))
                : activity.getString(R.string.media_speed, speedLabel(appliedSpeed));
        var labels = new java.util.ArrayList<>(java.util.List.of(speed, activity.getString(R.string.media_jump),
                activity.getString(repeat ? R.string.media_repeat_disable : R.string.media_repeat_enable),
                activity.getString(muted ? R.string.media_unmute : R.string.media_mute),
                activity.getString(R.string.media_loop_range)));
        if (video) labels.add(activity.getString(fillVideo ? R.string.media_video_fit : R.string.media_video_fill));
        showPrivate(UiControls.menu(new CaptureProtection.DialogBuilder(activity).setTitle(R.string.media_playback_options),
                labels.toArray(new String[0]), (dialog, action) -> {
                    if (!ready) return;
                    try {
                        if (action == 0) chooseSpeed();
                        else if (action == 1) choosePosition();
                        else if (action == 2) toggleRepeat();
                        else if (action == 3) {
                            float volume = muted ? 1f : 0f;
                            player.setVolume(volume, volume);
                            muted = !muted;
                        } else if (action == 4) chooseLoop();
                        else setVideoFill(!fillVideo);
                    } catch (IllegalStateException unavailable) { fail(); }
                }));
    }

    private void chooseSpeed() {
        String[] labels = new String[SPEEDS.length];
        int checked = -1;
        float candidate = Float.isFinite(nextSpeed) ? nextSpeed : appliedSpeed;
        for (int i = 0; i < labels.length; i++) {
            labels[i] = speedLabel(SPEEDS[i]);
            if (SPEEDS[i] == candidate) checked = i;
        }
        showPrivate(new CaptureProtection.DialogBuilder(activity).setTitle(R.string.media_speed_title)
                .setSingleChoiceItems(labels, checked, (dialog, selected) -> {
                    dialog.dismiss();
                    if (!ready) return;
                    if (playing) applySpeed(SPEEDS[selected]);
                    else nextSpeed = SPEEDS[selected];
                }).setNegativeButton(R.string.cancel, null));
    }

    private void applySpeed(float selected) {
        nextSpeed = Float.NaN;
        boolean accepted = false;
        try {
            player.setPlaybackParams(new PlaybackParams().allowDefaults().setSpeed(selected)
                    .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL));
            accepted = true;
        } catch (IllegalArgumentException | IllegalStateException unavailable) {}
        appliedSpeed = reportedSpeed();
        scheduleLoop();
        if (!accepted || !Float.isFinite(appliedSpeed) || Math.abs(appliedSpeed - selected) > .001f) {
            String result = activity.getString(R.string.media_speed_active, speedLabel(appliedSpeed));
            android.widget.Toast.makeText(activity, result, android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private float reportedSpeed() {
        try {
            float actual = player.getPlaybackParams().getSpeed();
            if (Float.isFinite(actual) && actual > 0f) return actual;
        } catch (IllegalStateException unavailable) {}
        return Float.NaN;
    }

    private String speedLabel(float speed) {
        return Float.isFinite(speed) ? speedText(speed)
                : activity.getString(R.string.media_speed_unknown);
    }

    static float[] speedChoices() { return SPEEDS.clone(); }

    static String speedText(float speed) { return java.text.NumberFormat.getNumberInstance().format(speed) + "×"; }

    private void choosePosition() {
        if (!ready) return;
        int duration = player.getDuration();
        if (duration <= 0) return;
        var input = new android.widget.EditText(activity);
        input.setSingleLine(true);
        input.setHint(R.string.media_jump_hint);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setSaveEnabled(false);
        AlertDialog dialog = new CaptureProtection.DialogBuilder(activity).setTitle(R.string.media_jump).setView(input)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int target = PlaybackTime.parseMillis(input.getText().toString(), duration);
            if (target < 0) {
                input.setError(activity.getString(R.string.media_jump_invalid));
                return;
            }
            dialog.dismiss();
            seek(target);
        });
    }

    private void chooseLoop() {
        int duration = player.getDuration();
        if (duration < 1000) return;
        int start = loop == null ? Math.min(player.getCurrentPosition(), duration - 1000) : loop.start();
        int end = loop == null ? (int) Math.min((long) start + 10_000, duration) : loop.end();
        LinearLayout fields = new LinearLayout(activity);
        fields.setOrientation(LinearLayout.VERTICAL);
        int inset = UiControls.dp(activity, 18);
        fields.setPadding(inset, 0, inset, 0);
        var startInput = addTimeField(fields, R.string.media_loop_start, start);
        var endInput = addTimeField(fields, R.string.media_loop_end, end);
        var builder = new CaptureProtection.DialogBuilder(activity).setTitle(R.string.media_loop_range).setView(fields)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, null);
        if (loop != null) builder.setNeutralButton(R.string.media_loop_clear, (dialog, which) -> {
            loop = null;
            scheduleLoop();
        });
        AlertDialog dialog = builder.create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (!ready) { dialog.dismiss(); return; }
            int in = PlaybackTime.parseMillis(startInput.getText().toString(), duration);
            int out = PlaybackTime.parseMillis(endInput.getText().toString(), duration);
            PlaybackRange range = PlaybackRange.within(in, out, duration);
            if (range == null) {
                (in < 0 ? startInput : endInput).setError(activity.getString(R.string.media_loop_invalid));
                return;
            }
            dialog.dismiss();
            try {
                player.setLooping(false);
                repeat = false;
                loop = range;
                updateButtons();
                seek(range.start());
            } catch (IllegalStateException unavailable) { fail(); }
        });
    }

    private android.widget.EditText addTimeField(LinearLayout fields, int label, int value) {
        var caption = new TextView(activity);
        caption.setText(label);
        fields.addView(caption);
        var input = new android.widget.EditText(activity);
        input.setId(View.generateViewId());
        caption.setLabelFor(input.getId());
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setSaveEnabled(false);
        input.setText(PlaybackTimeline.format(value));
        fields.addView(input);
        return input;
    }

    private void scheduleLoop() {
        loopHandler.removeCallbacks(checkLoop);
        if (playing && loop != null && !seeking) loopHandler.post(checkLoop);
    }

    private void checkLoop() {
        if (!ready || !playing || loop == null || seeking) return;
        try {
            int current = player.getCurrentPosition();
            if (current >= loop.end()) seek(loop.start());
            else loopHandler.postDelayed(checkLoop, loop.checkAfter(current, appliedSpeed));
        } catch (IllegalStateException unavailable) { fail(); }
    }

    private void showPrivate(AlertDialog.Builder builder) {
        AlertDialog dialog = builder.create();
        dialog.show();
    }

    void pause() {
        autoStartPending = false;
        loopHandler.removeCallbacks(checkLoop);
        if (ready && playing) {
            try { player.pause(); } catch (IllegalStateException ignored) {}
        }
        playing = false;
        if (focused) { focused = false; audio.abandonAudioFocusRequest(focus); }
        timeline.stop();
        updateButtons();
    }

    private void skip(int offset) {
        if (!ready) return;
        seek((int) Math.max(0, Math.min(player.getDuration(), player.getCurrentPosition() + (long) offset)));
    }

    private void seek(int position) {
        if (!ready) return;
        if (loop != null && !loop.contains(position)) position = loop.start();
        try {
            seeking = true;
            loopHandler.removeCallbacks(checkLoop);
            player.seekTo(position, MediaPlayer.SEEK_CLOSEST);
            timeline.showPosition(position);
        } catch (IllegalStateException failure) { fail(); }
    }

    private void releasePlayer() {
        pause();
        ready = false;
        seeking = false;
        restartAfterSeek = false;
        if (player != null) { player.release(); player = null; }
        if (containerSource != null) { containerSource.close(); containerSource = null; }
        timeline.configure(0);
        updateButtons();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        releasePlayer();
    }

    static int[] fit(int width, int height, int sourceWidth, int sourceHeight) {
        if (width <= 0 || height <= 0 || sourceWidth <= 0 || sourceHeight <= 0) return new int[]{width, height};
        if ((long) width * sourceHeight > (long) height * sourceWidth) {
            width = Math.max(1, (int) ((long) height * sourceWidth / sourceHeight));
        } else {
            height = Math.max(1, (int) ((long) width * sourceHeight / sourceWidth));
        }
        return new int[]{width, height};
    }

    private static final class VideoSurface extends SurfaceView {
        private int videoWidth, videoHeight;
        private boolean fill;

        VideoSurface(Activity activity) { super(activity); }

        void setVideoSize(int width, int height) {
            if (width <= 0 || height <= 0 || (width == videoWidth && height == videoHeight)) return;
            videoWidth = width;
            videoHeight = height;
            if (!fill) getHolder().setFixedSize(width, height);
            requestLayout();
        }

        void setFill(boolean enabled) {
            fill = enabled;
            if (enabled || videoWidth == 0 || videoHeight == 0) getHolder().setSizeFromLayout();
            else getHolder().setFixedSize(videoWidth, videoHeight);
            requestLayout();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
            if (fill) {
                setMeasuredDimension(width, height);
                return;
            }
            int[] size = fit(width, height, videoWidth, videoHeight);
            setMeasuredDimension(size[0], size[1]);
        }
    }
}
