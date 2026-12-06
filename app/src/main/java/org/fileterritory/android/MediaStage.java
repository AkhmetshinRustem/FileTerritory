package org.fileterritory.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

final class MediaStage extends LinearLayout {
    final ContentFrame content;
    final LinearLayout header, footer;
    final TextView title;
    private final Window window;
    private boolean immersive;

    MediaStage(Activity activity, Window window, Runnable close) {
        super(activity);
        this.window = window;
        window.setDecorFitsSystemWindows(false);
        setOrientation(VERTICAL);
        setBackgroundColor(Color.BLACK);
        content = new ContentFrame(activity);
        content.setClipChildren(true);
        int panel = Appearance.palette(activity).panel();
        header = new LinearLayout(activity);
        header.setBackgroundColor(panel);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(control("×", R.string.close, close));
        title = new TextView(activity);
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        addView(header, new LayoutParams(-1, -2));
        addView(content, new LayoutParams(-1, 0, 1));
        footer = UiControls.column(activity, 700);
        footer.setOrientation(LinearLayout.VERTICAL);
        FrameLayout controlDock = new FrameLayout(activity);
        controlDock.setBackgroundColor(panel);
        controlDock.addView(footer, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        addView(controlDock, new LayoutParams(-1, -2));
        setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
    }

    static Dialog privateDialog(Activity activity) {
        Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        return dialog;
    }

    static final class ContentFrame extends FrameLayout {
        ContentFrame(Activity activity) { super(activity); }

        @Override public boolean performClick() { return super.performClick(); }
    }

    Button control(String glyph, int label, Runnable action) {
        return UiControls.icon(getContext(), glyph, label, Color.WHITE, Color.TRANSPARENT, action);
    }

    void immersive(boolean enabled) {
        immersive = enabled;
        WindowInsetsController controller = window.getInsetsController();
        if (controller == null) return;
        controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        if (enabled) controller.hide(WindowInsets.Type.systemBars());
        else controller.show(WindowInsets.Type.systemBars());
        requestApplyInsets();
    }

    boolean isImmersive() { return immersive; }

    void showControls(boolean show) {
        int visibility = show ? View.VISIBLE : View.GONE;
        header.setVisibility(visibility);
        ((View) footer.getParent()).setVisibility(visibility);
    }

    void toggleControls() { showControls(header.getVisibility() != View.VISIBLE); }
}
