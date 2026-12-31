package com.privacylock;

import android.app.admin.DeviceAdminReceiver;
import android.content.ComponentName;
import android.content.Context;

/** Kept only so a device owner set by an older version (3.1) can be removed from the Status tab. */
public class AdminReceiver extends DeviceAdminReceiver {
    static ComponentName component(Context c) {
        return new ComponentName(c, AdminReceiver.class);
    }
}
