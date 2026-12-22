package com.privacylock;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.provider.Settings;
import java.net.InetAddress;

/** Detects GrapheneOS's Network permission being off for Privacy Lock, and reminds about it. */
final class NetCheck {
    private static final String CH = "reminders";
    private static final String P_LAST_NOTIFY = "net_reminder_ts";

    private NetCheck() {}

    /** true = app can use the network, false = phone is online but the app is blocked, null = phone offline. Blocking. */
    static Boolean test(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network n = cm.getActiveNetwork();
        NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
        if (nc == null || !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return null;
        try {
            InetAddress.getByName("api.nextdns.io");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static void openAppSettings(Context c) {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    @Deprecated
    static void remindDialog(Activity a) {
        if (a.isFinishing()) return;
        new AlertDialog.Builder(a)
                .setTitle("Network permission needed")
                .setMessage("Privacy Lock can't reach the internet, so the Log tab can't show domains (NextDNS) or server names.\n\n"
                        + "Allow it: Settings → Apps → Privacy Lock → Permissions → Network.")
                .setPositiveButton("Open settings", (d, w) -> openAppSettings(a))
                .setNegativeButton("Later", null)
                .show();
    }

}
