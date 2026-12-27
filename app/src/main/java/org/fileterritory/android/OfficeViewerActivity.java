package org.fileterritory.android;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.concurrent.Executors;

public final class OfficeViewerActivity extends Activity {
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private OfficeText.Preview preview;
    private int previewCharacters;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        var source = getIntent().getData();
        String name = getIntent().getStringExtra("name");
        if (source == null || name == null) { finish(); return; }
        var palette = Appearance.palette(this);
        var root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        Appearance.backdrop(root, palette, Appearance.effects(this));
        var toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(palette.panel());
        toolbar.addView(UiControls.icon(this, "←", R.string.close, palette.foreground(), Color.TRANSPARENT, this::finish));
        var title = new TextView(this);
        title.setText(name);
        title.setTextColor(palette.foreground());
        title.setTextSize(17);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setAccessibilityHeading(true);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        toolbar.addView(UiControls.icon(this, "info", R.string.properties, palette.foreground(), Color.TRANSPARENT,
                () -> ItemProperties.showFile(this, source, name, info -> {
                    if (preview == null) return;
                    info.addIfPresent(R.string.property_title, preview.title());
                    info.addIfPresent(R.string.property_author, preview.author());
                    info.add(R.string.property_preview_length, java.text.NumberFormat.getIntegerInstance().format(previewCharacters));
                })));
        toolbar.addView(UiControls.icon(this, "convert", R.string.convert_action, palette.foreground(), Color.TRANSPARENT, () ->
                startActivity(new Intent(this, ConverterActivity.class).setData(source).putExtra("name", name))));
        root.addView(toolbar);

        var scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        var paper = UiControls.column(this, 760);
        paper.setOrientation(LinearLayout.VERTICAL);
        int space = UiControls.dp(this, 20);
        paper.setPadding(space, space, space, space);
        var body = new TextView(this);
        body.setTextColor(palette.foreground());
        body.setTextSize(16);
        body.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        body.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        body.setLineSpacing(UiControls.dp(this, 4), 1);
        body.setText(R.string.loading);
        body.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        paper.addView(body, new LinearLayout.LayoutParams(-1, -2));
        scroll.addView(paper, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        setContentView(root);
        root.requestApplyInsets();

        worker.execute(() -> {
            OfficeText.Preview extracted = null;
            int characters = 0;
            try (var input = RemoteDocumentsProvider.openTransferInput(getContentResolver(), source, null)) {
                if (input == null) throw new IOException("Missing document");
                extracted = OfficeText.preview(input, FileTypes.extension(name));
                characters = extracted.text().codePointCount(0, extracted.text().length());
            } catch (IOException | RuntimeException | LinkageError ignored) {}
            OfficeText.Preview result = extracted;
            int count = characters;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                preview = result;
                previewCharacters = count;
                String content = result == null ? null : result.text();
                body.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_NONE);
                if (content == null) body.setText(R.string.office_error);
                else if (content.isBlank()) body.setText(R.string.office_empty);
                else {
                    body.setTextIsSelectable(true);
                    body.setText(content);
                }
            });
        });
    }

    @Override protected void onDestroy() { worker.shutdownNow(); super.onDestroy(); }
}
