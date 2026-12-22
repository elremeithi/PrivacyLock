package com.privacylock;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ImageView;

final class MicPrompt {
    static final String PREFIX = "privacy_choice_";
    private static final String[] LABEL = {"Microphone", "Camera", "Location"};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile String foreground;
    private static final String[] allowedOnce = new String[3];
    private static final boolean[] asked = new boolean[3];
    private static Runnable currentReapply;
    private static WindowManager wm;
    private static android.view.View view;

    static int choice(SharedPreferences p, int sensor, String pkg) {
        int value = p.getInt(PREFIX + sensor + "_" + pkg, 0);
        return value >= 0 && value <= 2 ? value : 0;
    }

    static void setChoice(SharedPreferences p, int sensor, String pkg, int value) {
        if (pkg.equals(allowedOnce[sensor])) allowedOnce[sensor] = null;
        p.edit().putInt(PREFIX + sensor + "_" + pkg, value).apply();
    }

    static void setChoices(SharedPreferences p, int sensor, java.util.Set<String> packages, int value) {
        if (packages.isEmpty()) return;
        if (packages.contains(allowedOnce[sensor])) allowedOnce[sensor] = null;
        SharedPreferences.Editor edit = p.edit();
        for (String pkg : packages) edit.putInt(PREFIX + sensor + "_" + pkg, value);
        edit.apply();
    }

    static boolean isAllowed(SharedPreferences p, int sensor, String pkg) {
        return pkg != null && (pkg.equals(allowedOnce[sensor])
                || p.getInt(PREFIX + sensor + "_" + pkg, 0) == 1);
    }

    static void advance(String pkg) {
        if (pkg == null || pkg.equals(foreground)) return;
        foreground = pkg;
        java.util.Arrays.fill(allowedOnce, null);
        java.util.Arrays.fill(asked, false);
        MAIN.post(MicPrompt::remove);
    }

    static void foreground(Context c, String pkg, Runnable reapply) {
        if (!pkg.equals(foreground)) return;
        currentReapply = reapply;
        MAIN.post(() -> next(c, pkg));
        MAIN.postDelayed(() -> next(c, pkg), 1800);
    }

    private static void next(Context c, String pkg) {
        if (!pkg.equals(foreground) || view != null || !Settings.canDrawOverlays(c)) return;
        SharedPreferences p = Actions.prefs(c);
        for (int i = 0; i < 3; i++) {
            boolean locationPermission = c.getPackageManager().checkPermission(android.Manifest.permission.ACCESS_FINE_LOCATION, pkg)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED
                    || c.getPackageManager().checkPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION, pkg)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
            boolean active = i == 2 ? locationPermission && FakeLocation.delivering && FakeLocation.wantsFake(c, p, pkg)
                    : BlockList.blocked(c, p, i, pkg)
                        && (i != 0 || !BlockList.inCall(c))
                        && Boolean.TRUE.equals(Actions.sensorBlocked(i == 0 ? MicCam.MIC : MicCam.CAM));
            if (active && !isAllowed(p, i, pkg) && !asked[i]
                    && p.getInt(PREFIX + i + "_" + pkg, 0) == 0) {
                asked[i] = true;
                show(c, pkg, i);
                return;
            }
        }
    }

    static void close() {
        foreground = null;
        java.util.Arrays.fill(allowedOnce, null);
        java.util.Arrays.fill(asked, false);
        MAIN.post(MicPrompt::remove);
    }

    private static void remove() {
        if (view != null && wm != null) {
            try { wm.removeView(view); } catch (IllegalArgumentException ignored) {}
        }
        view = null;
    }

    private static void show(Context c, String pkg, int sensor) {
        if (!pkg.equals(foreground)) return;
        remove();
        wm = c.getSystemService(WindowManager.class);
        float d = c.getResources().getDisplayMetrics().density;
        int pad = (int)(20*d);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(20, 29, 29)); bg.setCornerRadius(20*d);
        bg.setStroke((int)Math.max(1,d), Color.rgb(52, 102, 86));
        box.setBackground(bg);
        ImageView icon = new ImageView(c);
        icon.setImageResource(R.mipmap.ic_launcher);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams((int)(48*d), (int)(48*d));
        ip.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(icon, ip);
        TextView title = new TextView(c);
        title.setText(LABEL[sensor] + (sensor == 0 ? " silenced" : sensor == 1 ? " blocked" : " faked")); title.setTextColor(0xff9be9ce);
        title.setTextSize(20); title.setGravity(Gravity.CENTER);
        title.setPadding(0, (int)(12*d), 0, (int)(8*d));
        box.addView(title);
        TextView message = new TextView(c);
        message.setText(AllowList.label(c, pkg) + (sensor == 2 ? " is receiving a fake location. Allow real location?" : " is blocked. Allow " + LABEL[sensor].toLowerCase(java.util.Locale.ROOT) + " access?"));
        message.setTextColor(Color.WHITE); message.setTextSize(15); message.setGravity(Gravity.CENTER);
        box.addView(message);
        CheckBox remember = new CheckBox(c);
        remember.setText("Remember choice for Don’t allow"); remember.setTextColor(0xffd7e6df);
        remember.setButtonTintList(android.content.res.ColorStateList.valueOf(0xff8ce2c3));
        add(c, box, sensor == 2 ? "Real Now" : sensor == 0 ? "Mic Access Now" : "Camera Access Now", () -> {
            allowedOnce[sensor] = pkg;
            remove();
            if (currentReapply != null) currentReapply.run();
            MAIN.postDelayed(() -> next(c, pkg), 500);
        });
        add(c, box, sensor == 2 ? "Real Always" : sensor == 0 ? "Mic Access Always" : "Camera Access Always", () -> {
            Actions.prefs(c).edit().putInt(PREFIX + sensor + "_" + pkg, 1).apply();
            remove();
            if (currentReapply != null) currentReapply.run();
            MAIN.postDelayed(() -> next(c, pkg), 500);
        });
        add(c, box, sensor == 2 ? "Don't allow (Keep Fake)" : sensor == 0 ? "Don't Allow (Keep Silenced)" : "Don't Allow (Keep Blank)", () -> {
            if (remember.isChecked()) Actions.prefs(c).edit().putInt(PREFIX + sensor + "_" + pkg, 2).apply();
            remove();
            MAIN.postDelayed(() -> next(c, pkg), 500);
        });
        box.addView(remember);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                Math.min(c.getResources().getDisplayMetrics().widthPixels - (int)(40*d), (int)(380*d)),
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        try { wm.addView(box, lp); view = box; }
        catch (RuntimeException e) { asked[sensor] = false; }
    }

    private static void add(Context c, LinearLayout box, String label, Runnable action) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(0xffc3ffea);
        float density = c.getResources().getDisplayMetrics().density;
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(0xff183b31);
        surface.setCornerRadius(10 * density);
        surface.setStroke(Math.max(1, (int) density), 0xff5a9d84);
        b.setBackgroundTintList(null);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x668ce2c3), surface, null));
        b.setMinHeight((int) (48 * density));
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = (int) (6 * density);
        box.addView(b, params);
    }
}
