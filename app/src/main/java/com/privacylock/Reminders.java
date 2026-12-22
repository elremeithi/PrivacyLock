package com.privacylock;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;

/** Background reminders when a missing permission stops a feature from working. Each at most every 6 h. */
final class Reminders {
    private static final String CH = "reminders";
    private static final long EVERY = 6 * 3600_000L;

    private Reminders() {}

    /** Shizuku not running or not allowed: nothing can be switched. */
    static void shizuku(Context c) {
        boolean running = Shell.waitForBinder(500);
        Intent open = c.getPackageManager().getLaunchIntentForPackage(running ? c.getPackageName() : StatusPage.SHIZUKU_PKG);
        if (open == null) open = new Intent(c, MainActivity.class);
        post(c, 10, "shizuku",
                running ? "Privacy Lock isn't allowed to use Shizuku" : "Shizuku isn't running",
                running ? "Open Privacy Lock → Status → Grant" : "Start Shizuku so Privacy Lock can switch location, camera, mic and DNS", open);
    }

    /** GrapheneOS Network permission off. */
    static void network(Context c) {
        post(c, 11, "network", "Privacy Lock needs the Network permission",
                "Tap → Permissions → Network → Allow. Needed for NextDNS domains in the log.", appSettings(c));
    }

    /** Allowed apps set up but no usage access. */
    static void usageAccess(Context c) {
        post(c, 12, "usage", "Allowed apps can't work yet",
                "Privacy Lock needs usage access to see which app is open. Tap to open Privacy Lock → Status → Grant.",
                new Intent(c, MainActivity.class));
    }

    /** Battery optimization on while a feature runs in the background. */
    static void batteryIfNeeded(Context c) {
        if (c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName())) return;
        post(c, 13, "battery", "Set Privacy Lock's battery to Unrestricted",
                "Otherwise Android may stop it and locks or network changes get missed. Tap → Battery → Unrestricted.", appSettings(c));
    }

    static Intent appSettings(Context c) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName()));
    }

    private static void post(Context c, int id, String key, String title, String text, Intent tap) {
        android.content.SharedPreferences p = Actions.prefs(c);
        long now = System.currentTimeMillis();
        if (now - p.getLong("remind_" + key, 0) < EVERY) return;
        p.edit().putLong("remind_" + key, now).apply();
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "Reminders", NotificationManager.IMPORTANCE_DEFAULT));
        tap.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, id, tap, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_stat_shield)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        try { nm.notify(id, n); } catch (SecurityException ignored) {}
    }

    /** Clears a reminder's throttle so it can show again right away (after the user fixed and re-broke it). */
    static void reset(Context c, String key) {
        Actions.prefs(c).edit().remove("remind_" + key).apply();
    }
}
