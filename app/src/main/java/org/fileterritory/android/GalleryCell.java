package org.fileterritory.android;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

final class GalleryCell extends FrameLayout {
    private final TextView badge;

    GalleryCell(Context context) {
        super(context);
        badge = new TextView(context);
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(12);
        badge.setGravity(Gravity.CENTER);
        badge.setBackgroundColor(0xB0000000);
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY));
    }

    void showBadge(boolean selected, boolean video) {
        if (badge.getParent() == null) {
            int side = UiControls.dp(getContext(), 24);
            addView(badge, new LayoutParams(side, side, Gravity.TOP | Gravity.END));
        }
        badge.setText(selected ? "✓" : "▶");
        badge.setVisibility(selected || video ? VISIBLE : GONE);
    }

    static void compactLabel(TextView view, int size, float scale) {
        int inset = UiControls.dp(view.getContext(), 4);
        view.setTextSize(size * scale);
        view.setIncludeFontPadding(false);
        view.setPadding(inset, 0, inset, 0);
        view.setSingleLine(true);
        view.setEllipsize(android.text.TextUtils.TruncateAt.END);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
}
