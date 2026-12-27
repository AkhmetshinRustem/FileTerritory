package org.fileterritory.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.Spannable;
import android.text.TextWatcher;
import android.text.Editable;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.Session;
import com.termux.terminal.KeyHandler;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.terminal.TextStyle;
import com.termux.view.TerminalRenderer;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class SshTerminal implements AutoCloseable {
    private final Activity activity;
    private final Session session;
    private final Dialog dialog;
    private final TextView status;
    private final Screen screen;
    private final TerminalEmulator emulator;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayBlockingQueue<byte[]> received = new ArrayBlockingQueue<>(48);
    private final ThreadPoolExecutor sender = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(64), new ThreadPoolExecutor.AbortPolicy());
    private final java.util.concurrent.ExecutorService reader = Executors.newSingleThreadExecutor();
    private volatile ChannelShell channel;
    private volatile OutputStream output;
    private volatile boolean closed;
    private volatile boolean finished;
    private boolean control;
    private volatile int columns = 80, rows = 24, cellWidth = 8, cellHeight = 16;
    private final java.util.concurrent.atomic.AtomicBoolean scheduled = new java.util.concurrent.atomic.AtomicBoolean();

    SshTerminal(Activity activity, Session session, String hostname) {
        this.activity = activity;
        this.session = session;
        var palette = Appearance.palette(activity);
        emulator = new TerminalEmulator(new TerminalOutput() {
            @Override public void write(byte[] data, int offset, int count) { send(Arrays.copyOfRange(data, offset, offset + count)); }
            @Override public void titleChanged(String previous, String current) {}
            @Override public void onCopyTextToClipboard(String text) {}
            @Override public void onPasteTextFromClipboard() {}
            @Override public void onBell() {}
            @Override public void onColorsChanged() { updateColors(); }
        }, columns, rows, cellWidth, cellHeight, 1500, null);
        updateColors();
        screen = new Screen(activity);
        dialog = MediaStage.privateDialog(activity);
        var root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        Appearance.backdrop(root, palette, Appearance.effects(activity));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
            root.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        var toolbar = new LinearLayout(activity);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(palette.panel());
        toolbar.addView(UiControls.icon(activity, "←", R.string.back, palette.accent(), Color.TRANSPARENT, dialog::dismiss));
        var header = new TextView(activity);
        header.setText(hostname);
        header.setTextColor(palette.foreground());
        header.setTextSize(17);
        header.setSingleLine(true);
        header.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.setAccessibilityHeading(true);
        toolbar.addView(header, new LinearLayout.LayoutParams(0, -2, 1));
        toolbar.addView(UiControls.icon(activity, "rename", R.string.ssh_command, palette.accent(), Color.TRANSPARENT, this::compose));
        toolbar.addView(UiControls.icon(activity, "×", R.string.ssh_disconnect_terminal, palette.foreground(), Color.TRANSPARENT, this::close));
        root.addView(toolbar);
        status = new TextView(activity);
        status.setText(R.string.loading);
        status.setTextColor(palette.muted());
        status.setPadding(UiControls.dp(activity, 14), UiControls.dp(activity, 3), 0, UiControls.dp(activity, 3));
        root.addView(status);
        root.addView(screen, new LinearLayout.LayoutParams(-1, 0, 1));
        var keyScroll = new HorizontalScrollView(activity);
        keyScroll.setHorizontalScrollBarEnabled(false);
        var keys = new LinearLayout(activity);
        keys.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        keys.setBackgroundColor(palette.panel());
        Button ctrl = UiControls.text(activity, "Ctrl", palette.accent(), Color.TRANSPARENT, palette.accent(), () -> {});
        ctrl.setOnClickListener(view -> { control = !control; ctrl.setSelected(control); ctrl.setText(control ? "Ctrl ✓" : "Ctrl"); });
        keys.addView(ctrl);
        addKey(keys, "Esc", KeyEvent.KEYCODE_ESCAPE);
        addKey(keys, "Tab", KeyEvent.KEYCODE_TAB);
        addKey(keys, "↑", KeyEvent.KEYCODE_DPAD_UP);
        addKey(keys, "↓", KeyEvent.KEYCODE_DPAD_DOWN);
        addKey(keys, "←", KeyEvent.KEYCODE_DPAD_LEFT);
        addKey(keys, "→", KeyEvent.KEYCODE_DPAD_RIGHT);
        keys.addView(UiControls.text(activity, "Ctrl+C", palette.accent(), Color.TRANSPARENT, palette.accent(), () -> sendText("\u0003")));
        keyScroll.addView(keys);
        root.addView(keyScroll);
        dialog.setContentView(root);
        dialog.getWindow().setDecorFitsSystemWindows(false);
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        show();
        reader.execute(this::read);
    }

    void show() {
        if (closed) return;
        dialog.show();
        dialog.getWindow().setLayout(-1, -1);
        screen.requestFocus();
        screen.requestApplyInsets();
    }

    private void addKey(LinearLayout row, String label, int code) {
        var palette = Appearance.palette(activity);
        row.addView(UiControls.text(activity, label, palette.foreground(), Color.TRANSPARENT, palette.accent(), () -> key(code, 0)));
    }

    private void compose() {
        var field = new EditText(activity);
        field.setTextDirection(View.TEXT_DIRECTION_LTR);
        field.setTextSize(TerminalAppearance.size(activity));
        field.setTypeface(TerminalAppearance.typeface(activity));
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setSingleLine();
        field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4096)});
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                for (ForegroundColorSpan span : text.getSpans(0, text.length(), ForegroundColorSpan.class)) text.removeSpan(span);
                for (var token : CodeSyntax.scan(text.toString(), CodeSyntax.Mode.SHELL)) {
                    int color = switch (token.kind()) {
                        case KEYWORD, TAG, PROPERTY -> 0xff75bfff;
                        case STRING -> 0xffa6d78f;
                        case COMMENT -> 0xff95a5ad;
                        default -> 0xffffc277;
                    };
                    text.setSpan(new ForegroundColorSpan(color), token.start(), token.end(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        });
        new CaptureProtection.DialogBuilder(activity).setTitle(R.string.ssh_command).setView(field)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ssh_send, (d, which) -> sendText(field.getText().toString() + "\r")).show();
    }

    private void read() {
        ChannelShell opened = null;
        try {
            opened = (ChannelShell) session.openChannel("shell");
            channel = opened;
            opened.setPtyType("xterm-256color", columns, rows, columns * cellWidth, rows * cellHeight);
            try (var input = opened.getInputStream(); var stream = opened.getOutputStream()) {
                opened.connect(RemoteStorage.TIMEOUT_MILLIS);
                if (closed) return;
                output = stream;
                main.post(() -> { if (!closed) status.setText(R.string.remote_connected); });
                byte[] buffer = new byte[16384];
                int count;
                while (!closed && (count = input.read(buffer)) != -1) {
                    if (count == 0) continue;
                    received.put(Arrays.copyOf(buffer, count));
                    scheduleDrain();
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException | com.jcraft.jsch.JSchException | RuntimeException unavailable) {
            main.post(() -> { if (!closed) status.setText(R.string.ssh_shell_failed); });
            return;
        } finally {
            finished = true;
            output = null;
            if (opened != null) opened.disconnect();
        }
        main.post(() -> { if (!closed) status.setText(R.string.ssh_disconnected); });
    }

    private void scheduleDrain() {
        if (scheduled.compareAndSet(false, true)) main.post(this::drain);
    }

    private void drain() {
        if (!closed) {
            long deadline = System.nanoTime() + 4_000_000L;
            for (int i = 0; i < 32 && System.nanoTime() < deadline; i++) {
                byte[] bytes = received.poll();
                if (bytes == null) break;
                emulator.append(bytes, bytes.length);
            }
            screen.invalidate();
        }
        scheduled.set(false);
        if (!closed && !received.isEmpty() && scheduled.compareAndSet(false, true)) screen.postOnAnimation(this::drain);
    }

    private void updateColors() {
        if (emulator == null) return;
        var colors = emulator.mColors.mCurrentColors;
        colors[TextStyle.COLOR_INDEX_BACKGROUND] = TerminalAppearance.color(activity, true);
        colors[TextStyle.COLOR_INDEX_FOREGROUND] = TerminalAppearance.color(activity, false);
        colors[TextStyle.COLOR_INDEX_CURSOR] = colors[TextStyle.COLOR_INDEX_FOREGROUND];
    }

    private void sendText(String text) { send(text.getBytes(StandardCharsets.UTF_8)); }

    private void send(byte[] bytes) {
        if (closed || output == null || bytes.length > 65_536) return;
        submit(() -> {
            try {
                var stream = output;
                if (stream != null) { stream.write(bytes); stream.flush(); }
            } catch (IOException unavailable) {
                main.post(() -> { if (!closed) status.setText(R.string.ssh_disconnected); });
            }
        });
    }

    private void submit(Runnable action) {
        try { sender.execute(action); }
        catch (java.util.concurrent.RejectedExecutionException full) {
            if (!closed) main.post(() -> { if (!closed) status.setText(R.string.ssh_input_busy); });
        }
    }

    private boolean key(int code, int mode) {
        String value = KeyHandler.getCode(code, mode, emulator.isCursorKeysApplicationMode(), emulator.isKeypadApplicationMode());
        if (value == null) return false;
        sendText(value);
        return true;
    }

    boolean ended() { return closed || finished; }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (dialog.isShowing()) dialog.dismiss();
        reader.shutdownNow();
        sender.shutdownNow();
        received.clear();
        var shell = channel;
        if (shell != null) new Thread(shell::disconnect, "ssh-shell-close").start();
    }

    private final class Screen extends View {
        private final TerminalRenderer renderer;
        private int topRow;
        private float downY;
        private int history;
        private final PanMomentum momentum = new PanMomentum(this, (x, y) -> {
            topRow = -history - Math.round((float) y / cellHeight);
            invalidate();
        });
        private boolean dragged;

        Screen(Context context) {
            super(context);
            setFocusableInTouchMode(true);
            float pixels = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                    TerminalAppearance.size(activity), getResources().getDisplayMetrics());
            var font = TerminalAppearance.typeface(activity);
            var paint = new Paint();
            paint.setTypeface(font);
            paint.setTextSize(Math.round(pixels));
            cellWidth = Math.max(1, (int) Math.ceil(paint.measureText("X")));
            cellHeight = Math.max(1, (int) Math.ceil(paint.getFontSpacing()));
            renderer = new TerminalRenderer(Math.round(pixels), font);
            setContentDescription(activity.getString(R.string.ssh_terminal));
        }

        @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            if (emulator == null) return;
            var buffer = emulator.getScreen();
            int first = Math.max(-buffer.getActiveTranscriptRows(), Math.min(0, topRow));
            String visible = buffer.getSelectedText(0, first, columns - 1, first + rows - 1, false).trim();
            if (!visible.isEmpty()) info.setText(visible);
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            if (w == 0 || h == 0) return;
            columns = Math.max(4, Math.min(300, w / cellWidth));
            rows = Math.max(4, Math.min(160, h / cellHeight - 1));
            emulator.resize(columns, rows, cellWidth, cellHeight);
            var shell = channel;
            if (shell != null && shell.isConnected()) submit(() -> shell.setPtySize(columns, rows, columns * cellWidth, rows * cellHeight));
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawColor(emulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND]);
            topRow = Math.max(-emulator.getScreen().getActiveTranscriptRows(), Math.min(0, topRow));
            renderer.render(emulator, canvas, topRow, -1, -1, -1, -1);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            momentum.track(event, 0, -(history + topRow) * (float) cellHeight, 0, history * (float) cellHeight);
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                history = emulator.getScreen().getActiveTranscriptRows();
                downY = event.getY();
                dragged = false;
                return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                int lines = (int) ((event.getY() - downY) / cellHeight);
                if (lines != 0) {
                    dragged = true;
                    topRow = Math.max(-emulator.getScreen().getActiveTranscriptRows(), Math.min(0, topRow - lines));
                    downY += lines * cellHeight;
                    invalidate();
                }
            }
            if (event.getActionMasked() == MotionEvent.ACTION_UP && !dragged) performClick();
            return true;
        }

        @Override public boolean performClick() {
            super.performClick();
            requestFocus();
            getContext().getSystemService(InputMethodManager.class).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
            return true;
        }

        @Override public boolean onCheckIsTextEditor() { return true; }

        @Override public InputConnection onCreateInputConnection(EditorInfo options) {
            options.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            options.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_ACTION_NONE;
            return new BaseInputConnection(this, false) {
                private String composition = "";

                @Override public boolean setComposingText(CharSequence text, int position) {
                    composition = text.toString();
                    return true;
                }

                @Override public boolean finishComposingText() {
                    if (!composition.isEmpty()) commitText(composition, 1);
                    return true;
                }

                @Override public boolean commitText(CharSequence text, int position) {
                    composition = "";
                    String value = text.toString().replace("\r\n", "\r").replace('\n', '\r');
                    if (control && value.length() == 1) {
                        char letter = Character.toUpperCase(value.charAt(0));
                        if (letter >= '@' && letter <= '_') value = String.valueOf((char) (letter & 31));
                    }
                    sendText(value);
                    momentum.stop();
                    topRow = 0;
                    invalidate();
                    return true;
                }
                @Override public boolean deleteSurroundingText(int before, int after) {
                    if (!composition.isEmpty()) {
                        int keep = Math.max(0, composition.codePointCount(0, composition.length()) - before);
                        composition = composition.substring(0, composition.offsetByCodePoints(0, keep));
                        return true;
                    }
                    if (before > 0) sendText("\u007f".repeat(Math.min(before, 128)));
                    if (after > 0) sendText("\u001b[3~".repeat(Math.min(after, 128)));
                    return true;
                }

                @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
                    return deleteSurroundingText(before, after);
                }
            };
        }

        @Override public boolean onKeyDown(int code, KeyEvent event) {
            if (code == KeyEvent.KEYCODE_BACK) return super.onKeyDown(code, event);
            int modes = event.isCtrlPressed() || control ? KeyHandler.KEYMOD_CTRL : 0;
            if (event.isAltPressed()) modes |= KeyHandler.KEYMOD_ALT;
            if (event.isShiftPressed()) modes |= KeyHandler.KEYMOD_SHIFT;
            if (key(code, modes)) return true;
            int value = event.getUnicodeChar();
            if (value == 0) return super.onKeyDown(code, event);
            if ((modes & KeyHandler.KEYMOD_CTRL) != 0 && value >= 32 && value < 127) value = Character.toUpperCase(value) & 31;
            sendText(new String(Character.toChars(value)));
            momentum.stop();
            topRow = 0;
            invalidate();
            return true;
        }
    }
}
