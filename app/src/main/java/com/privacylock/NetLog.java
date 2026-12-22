package com.privacylock;

import android.app.admin.DevicePolicyManager;
import android.content.Context;

/** Undo for the old device-owner logging method (version 3.1). */
final class NetLog {
    private NetLog() {}

    static boolean isOwner(Context c) {
        return c.getSystemService(DevicePolicyManager.class).isDeviceOwnerApp(c.getPackageName());
    }

    /** Turns network logging off and gives up device owner. */
    static String disable(Context c) {
        if (!isOwner(c)) return "Not device owner";
        DevicePolicyManager dpm = c.getSystemService(DevicePolicyManager.class);
        try { dpm.setNetworkLoggingEnabled(AdminReceiver.component(c), false); } catch (SecurityException ignored) {}
        dpm.clearDeviceOwnerApp(c.getPackageName());
        return isOwner(c) ? "✗ Still device owner" : "✓ Device owner removed";
    }
}
