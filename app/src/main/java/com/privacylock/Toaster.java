package com.privacylock;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/** Shows privacy status toasts from any thread. */
final class Toaster {
    static final String P_DETAIL = "toast_detail";
    static final String[] OPTIONS = {"Detailed", "Short", "Icons only"};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static String format(int detail, String detailed, String concise, String icons) {
        if (detail == 1) return concise;
        if (detail == 2) return icons;
        return detailed;
    }

    static void show(Context c, String detailed, String concise, String icons) {
        Context app = c.getApplicationContext();
        int detail = Actions.prefs(app).getInt(P_DETAIL, 0);
        post(app, format(detail, detailed, concise, icons));
    }

    static void showError(Context c, String message) {
        post(c.getApplicationContext(), message);
    }

    private static void post(Context app, String text) {
        MAIN.post(() -> {
            try { Toast.makeText(app, text, Toast.LENGTH_LONG).show(); } catch (Exception ignored) { }
        });
    }
}
