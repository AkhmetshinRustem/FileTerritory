package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.view.Window;
import android.view.WindowManager;

public final class CaptureProtection extends Application {
    static final String SETTING = "block_screenshots";

    static void apply(Window window) {
        if (Appearance.settings(window.getContext()).getBoolean(SETTING, true)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityPreCreated(Activity activity, Bundle state) { apply(activity.getWindow()); }
            @Override public void onActivityPreResumed(Activity activity) { apply(activity.getWindow()); }
            @Override public void onActivityCreated(Activity activity, Bundle state) {}
            @Override public void onActivityStarted(Activity activity) {}
            @Override public void onActivityResumed(Activity activity) {}
            @Override public void onActivityPaused(Activity activity) {}
            @Override public void onActivityStopped(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
            @Override public void onActivityDestroyed(Activity activity) {}
        });
    }

    static final class DialogBuilder extends AlertDialog.Builder {
        DialogBuilder(Context context) { super(context); }
        DialogBuilder(Context context, int theme) { super(context, theme); }

        @Override public AlertDialog create() {
            AlertDialog dialog = super.create();
            apply(dialog.getWindow());
            return dialog;
        }

        @Override public AlertDialog show() {
            AlertDialog dialog = create();
            dialog.show();
            return dialog;
        }
    }
}
