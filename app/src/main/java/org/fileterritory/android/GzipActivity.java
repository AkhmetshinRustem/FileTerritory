package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class GzipActivity extends Activity {
    private static final int CREATE = 61;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Uri source;
    private boolean compress, busy;
    private Button action;
    private TextView status;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        source = getIntent().getData();
        if (source == null) { finish(); return; }
        compress = getIntent().getBooleanExtra("compress", false);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        var palette = Appearance.palette(this);
        Appearance.backdrop(body, palette, Appearance.effects(this));
        setContentView(body);
        body.setOnApplyWindowInsetsListener((view, insets) -> {
            var b = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(b.left, b.top, b.right, b.bottom);
            return insets;
        });
        body.requestApplyInsets();
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(palette.panel());
        toolbar.addView(UiControls.icon(this, "×", R.string.close, palette.foreground(),
                android.graphics.Color.TRANSPARENT, this::closeScreen));
        TextView title = new TextView(this);
        title.setText(getIntent().getStringExtra("name"));
        title.setTextSize(17);
        title.setTextColor(palette.foreground());
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setAccessibilityHeading(true);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(toolbar);
        status = new TextView(this);
        status.setTextColor(palette.muted());
        int padding = UiControls.dp(this, 12);
        status.setPadding(padding, padding, padding, padding);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText(compress ? R.string.gzip_compress_note : R.string.gzip_unpack_note);
        body.addView(status);
        action = UiControls.text(this, getText(compress ? R.string.gzip_compress : R.string.gzip_unpack), palette.foreground(), palette.tile(), palette.accent(), this::choose);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(-2, -2);
        actionParams.setMarginStart(padding);
        body.addView(action, actionParams);
    }

    private void closeScreen() {
        if (busy) new CaptureProtection.DialogBuilder(this).setMessage(R.string.gzip_cancel)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ok, (d, w) -> finish()).show();
        else finish();
    }

    private void choose() {
        if (busy) return;
        String name = Objects.toString(getIntent().getStringExtra("name"), "data");
        String lower = name.toLowerCase(Locale.ROOT);
        String destination = compress ? name + ".gz" : lower.endsWith(".tgz")
                ? name.substring(0, name.length() - 4) + ".tar"
                : lower.endsWith(".gz") ? name.substring(0, name.length() - 3) : name + ".out";
        if (!ZipWriter.validName(destination)) destination = compress ? "data.gz" : "data";
        String mime = compress ? "application/gzip"
                : Objects.toString(ContainerPreview.mime(destination), "application/octet-stream");
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime).putExtra(Intent.EXTRA_TITLE, destination);
        try { startActivityForResult(pick, CREATE); }
        catch (RuntimeException unavailable) { status.setText(R.string.error); }
    }

    @Override protected void onActivityResult(int request, int outcome, Intent data) {
        super.onActivityResult(request, outcome, data);
        if (request != CREATE || outcome != RESULT_OK || data == null || data.getData() == null || busy) return;
        Uri target = data.getData();
        if (!"content".equals(target.getScheme()) || !DocumentsContract.isDocumentUri(this, target)
                || target.equals(source) || (Objects.equals(source.getAuthority(), target.getAuthority())
                && DocumentsContract.isDocumentUri(this, source)
                && DocumentsContract.getDocumentId(source).equals(DocumentsContract.getDocumentId(target)))) {
            status.setText(R.string.error);
            return;
        }
        busy = true;
        action.setEnabled(false);
        status.setText(R.string.loading);
        var progress = new ConversionProgress(this, R.string.convert_action, getIntent().getStringExtra("name"), "", null);
        progress.update(new FileConverter.Progress(R.string.conversion_writing, 0, 0, 0));
        worker.execute(() -> {
            int message = R.string.gzip_complete;
            try (InputStream input = getContentResolver().openInputStream(source);
                    OutputStream output = getContentResolver().openOutputStream(target, "w")) {
                if (input == null || output == null) throw new IOException("Missing stream");
                GzipStreams.transfer(input, output, compress, compress ? Long.MAX_VALUE : GzipStreams.MAX_EXPANDED);
            } catch (Exception failure) {
                message = R.string.gzip_failed;
                try {
                    if (!DocumentsContract.deleteDocument(getContentResolver(), target)) message = R.string.gzip_partial;
                } catch (Exception ignored) { message = R.string.gzip_partial; }
            }
            int result = message;
            runOnUiThread(() -> {
                progress.dismiss();
                if (isFinishing() || isDestroyed()) return;
                busy = false;
                action.setEnabled(true);
                status.setText(result);
            });
        });
    }

    @Override public void onBackPressed() {
        closeScreen();
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
