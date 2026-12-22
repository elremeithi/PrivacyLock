package com.privacylock;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import java.text.DateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;

/**
 * Allowed apps: when one of them comes to the front, turn its toggle (mic / camera / location)
 * back on. It stays on until the next lock at home turns it off again.
 */
final class AllowList {
    static final String P_MIC = "allow_mic", P_CAM = "allow_cam", P_LOC = "allow_loc";
    static final String[] KEYS = {P_MIC, P_CAM, P_LOC};
    static final String[] NAMES = {"Microphone", "Camera", "Location"};

    private AllowList() {}

    static Set<String> get(SharedPreferences p, String key) {
        return new HashSet<>(Actions.ssids(p, key)); // same one-per-line storage
    }

    static void set(SharedPreferences p, String key, Set<String> pkgs) {
        Actions.setSsids(p, key, new java.util.ArrayList<>(pkgs));
    }

    static boolean any(SharedPreferences p) {
        for (String k : KEYS) if (!get(p, k).isEmpty()) return true;
        return false;
    }

    static boolean hasUsageAccess(Context c) {
        AppOpsManager ops = c.getSystemService(AppOpsManager.class);
        return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.getPackageName())
                == AppOpsManager.MODE_ALLOWED;
    }

    /** Grants usage access (to see which app is in front) through Shizuku. Blocking. */
    static boolean grantUsageAccess(Context c) {
        if (hasUsageAccess(c)) return true;
        if (!Shell.waitForBinder(3000) || !Shell.hasPermission()) return false;
        Shell.run("appops set " + c.getPackageName() + " GET_USAGE_STATS allow");
        return hasUsageAccess(c);
    }

    /** Package of the app most recently brought to the front within the last few seconds, or null. */
    static String foreground(Context c) {
        UsageStatsManager usm = c.getSystemService(UsageStatsManager.class);
        long now = System.currentTimeMillis();
        UsageEvents ev = usm.queryEvents(now - 10_000, now);
        UsageEvents.Event e = new UsageEvents.Event();
        String last = null;
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e);
            if (e.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) last = e.getPackageName();
        }
        return last;
    }

    /** Turns on whatever the given app is allowed. Blocking. */
    static void onForeground(Context c, String pkg) {
        SharedPreferences p = Actions.prefs(c);
        boolean mic = get(p, P_MIC).contains(pkg) && !BlockList.blocked(c, p, 0, pkg),
                cam = get(p, P_CAM).contains(pkg) && !BlockList.blocked(c, p, 1, pkg),
                loc = get(p, P_LOC).contains(pkg);
        if (!mic && !cam && !loc) return;
        if (!Shell.waitForBinder(3000) || !Shell.hasPermission()) return;
        int u = Process.myUid() / 100000;
        StringBuilder log = new StringBuilder(DateFormat.getDateTimeInstance().format(new Date()))
                .append("  ALLOWED APP ").append(label(c, pkg)).append('\n');
        if (mic) {
            MicCam.unblockApp(c, MicCam.MIC, pkg, log);
            Toaster.show(c, "🎤 Microphone access given to " + label(c, pkg), "🎤 Mic access on", "🎤✅");
        }
        if (cam) MicCam.unblockApp(c, MicCam.CAM, pkg, log);
        if (loc) {
            if (Shell.run("cmd location is-location-enabled").out.contains("true")) log.append("• Location already on\n");
            else step(log, "Location on", "cmd location set-location-enabled true");
        }
        p.edit().putString(Actions.P_LAST, log.toString().trim()).apply();
    }

    private static void step(StringBuilder log, String label, String cmd) {
        Shell.Result r = Shell.run(cmd);
        if (r.ok() && cmd.startsWith("cmd sensor_privacy ")) {
            Boolean now = Actions.sensorBlocked(cmd.endsWith("microphone") ? 1 : 2);
            if (now != null && now) { log.append("✗ ").append(label).append(" — Android refused: phone is locked\n"); return; }
        }
        log.append(r.ok() ? "✓ " : "✗ ").append(label);
        if (!r.ok() && !r.out.isEmpty()) log.append(" — ").append(r.out.split("\n")[0]);
        log.append('\n');
    }

    static String label(Context c, String pkg) {
        try {
            return c.getPackageManager().getApplicationLabel(c.getPackageManager().getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }
}
