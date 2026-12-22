package com.privacylock;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import java.text.DateFormat;
import java.util.Date;
import java.util.Set;

/**
 * Virtually blocked apps: while one of them is in front, it gets a blank camera picture, a silent
 * microphone (Quick Settings toggles switched off for it) and a fake location. The app keeps its
 * permissions and doesn't know it is blocked. Everything goes back when another app comes to the front.
 */
final class BlockList {
    static final String P_MIC = "block_mic", P_CAM = "block_cam", P_LOC = "block_loc";
    static final String[] KEYS = {P_MIC, P_CAM, P_LOC};
    static final String[] NAMES = {"Microphone (silence)", "Camera (blank picture)", "Location (fake)"};
    static final String[] MODE_KEYS = {"block_mode_mic", "block_mode_cam", "block_mode_loc"};
    static final String[] MODES = {"Off", "Block only the listed apps", "Block all apps except the listed ones"};
    static final int OFF = 0, ONLY_LISTED = 1, ALL_EXCEPT = 2;
    private static final String F_MIC = "vb_mic_on", F_CAM = "vb_cam_on"; // we switched the toggle on

    private BlockList() {}

    /** Mode for mic(0) / camera(1) / location(2). Not chosen yet: allow-list mode if apps were picked. */
    static int mode(SharedPreferences p, int idx) {
        if (p.contains(MODE_KEYS[idx])) return p.getInt(MODE_KEYS[idx], OFF);
        return AllowList.get(p, KEYS[idx]).isEmpty() ? OFF : ALL_EXCEPT;
    }

    static final String P_ON = "vb_enabled";

    /** Master switch. First time: on if any block was already set up. */
    static boolean enabled(SharedPreferences p) {
        if (!p.contains(P_ON)) {
            boolean any = false;
            for (int i = 0; i < KEYS.length; i++) any |= mode(p, i) != OFF;
            p.edit().putBoolean(P_ON, any).apply();
            return any;
        }
        return p.getBoolean(P_ON, false);
    }

    static boolean ruleChanged(String key) {
        return key == null || P_ON.equals(key) || key.startsWith("block_");
    }

    static boolean active(SharedPreferences p, int i) {
        return enabled(p) && mode(p, i) != OFF;
    }

    static int savedMode(SharedPreferences p, int i) {
        int current = mode(p, i);
        return current != OFF ? current : p.getInt("saved_" + MODE_KEYS[i], ALL_EXCEPT);
    }

    static String scope(SharedPreferences p, int i) {
        int n = AllowList.get(p, KEYS[i]).size();
        if (savedMode(p, i) == ONLY_LISTED) return n == 0 ? "No apps selected" : "Listed apps only";
        return n == 0 ? "All apps" : "Except listed apps";
    }

    static void setSensor(Context c, int i, boolean on) {
        SharedPreferences p = Actions.prefs(c);
        updateRule(p, i, on);
        WatchService.sync(c);
        VbWidget.updateAll(c);
    }

    static void updateRule(SharedPreferences p, int i, boolean on) {
        SharedPreferences.Editor e = p.edit();
        // Resuming one sensor must not reactivate other paused rules.
        if (on && !enabled(p)) {
            for (int j = 0; j < KEYS.length; j++) {
                if (j != i) e.putInt("saved_" + MODE_KEYS[j], savedMode(p, j)).putInt(MODE_KEYS[j], OFF);
            }
            e.putBoolean(P_ON, true);
        }
        int rule = savedMode(p, i);
        e.putInt("saved_" + MODE_KEYS[i], rule).putInt(MODE_KEYS[i], on ? rule : OFF).apply();
    }

    /** Undoes everything virtual blocking did: toggles back on, every app's mic/camera put back. Blocking. */
    static String releaseAll(Context c) {
        SharedPreferences p = Actions.prefs(c);
        if (!Shell.waitForBinder(3000) || !Shell.hasPermission()) return "✗ Shizuku not running";
        int u = Process.myUid() / 100000;
        StringBuilder log = new StringBuilder(DateFormat.getDateTimeInstance().format(new Date())).append("  VIRTUAL BLOCK RELEASED\n");
        // toggles: unless the Lock feature is holding them off right now
        if (!p.getBoolean(Actions.S_MIC, false)) { Shell.run("cmd sensor_privacy disable " + u + " microphone"); log.append("✓ Microphone toggle on\n"); }
        if (!p.getBoolean(Actions.S_CAM, false)) { Shell.run("cmd sensor_privacy disable " + u + " camera"); log.append("✓ Camera toggle on\n"); }
        int n = 0;
        for (String l : p.getString(P_OPS, "").split("\n")) {
            String[] f = l.split("\\|");
            if (f.length != 3) continue;
            Shell.run("appops set --uid " + f[0] + " " + f[1] + " " + f[2]);
            n++;
        }
        if (n > 0) log.append("✓ Put back ").append(n).append(" app mic/camera setting").append(n == 1 ? "" : "s").append('\n');
        p.edit().putBoolean(F_MIC, false).putBoolean(F_CAM, false).putString(P_OPS, "")
                .putString(Actions.P_LAST, log.toString().trim()).apply();
        return log.toString().trim();
    }

    /** Turns virtual blocking on/off from the app, tile or widget. */
    static void setEnabled(Context c, boolean on) {
        Actions.prefs(c).edit().putBoolean(P_ON, on).commit();
        if (!on) { Context app = c.getApplicationContext(); new Thread(() -> releaseAll(app)).start(); }
        WatchService.sync(c);
        VbWidget.updateAll(c);
        try {
            android.service.quicksettings.TileService.requestListeningState(c,
                    new android.content.ComponentName(c, VbTile.class));
        } catch (RuntimeException ignored) {}
        Toaster.show(c, on ? "🛡 Virtual blocking on" : "🛡 Virtual blocking off",
                on ? "🛡 Blocking on" : "🛡 Blocking off", on ? "🛡✅" : "🛡⏸");
    }

    /** Should this app, in front, be fooled for mic(0) / camera(1) / location(2)? */
    static boolean blocked(Context c, SharedPreferences p, int idx, String pkg) {
        if (pkg == null || pkg.equals(c.getPackageName()) || pkg.equals("com.android.systemui")) return false;
        if (MicPrompt.isAllowed(p, idx, pkg)) return false;
        if (!enabled(p)) return false;
        int m = mode(p, idx);
        if (m == OFF) return false;
        boolean listed = AllowList.get(p, KEYS[idx]).contains(pkg);
        if (MicPrompt.choice(p, idx, pkg) != 2 && !(m == ONLY_LISTED ? listed : !listed)) return false;
        // Apps that can't use the mic/camera anyway (launcher, settings, …) don't count: switching the
        // toggles on for them only meant the next allowed app started with silence.
        if (idx < 2) {
            String perm = idx == 0 ? android.Manifest.permission.RECORD_AUDIO : android.Manifest.permission.CAMERA;
            if (c.getPackageManager().checkPermission(perm, pkg) != android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    static boolean any(SharedPreferences p) {
        if (enabled(p)) for (int i = 0; i < KEYS.length; i++) if (mode(p, i) != OFF) return true;
        return pending(p);
    }

    static boolean locOn(SharedPreferences p) { return enabled(p) && mode(p, 2) != OFF; }

    static boolean inCall(Context c) {
        android.media.AudioManager a = c.getSystemService(android.media.AudioManager.class);
        int m = a == null ? 0 : a.getMode();
        // Only real phone calls. App calls (WhatsApp etc., "in communication") follow your list.
        return m == android.media.AudioManager.MODE_RINGTONE || m == android.media.AudioManager.MODE_IN_CALL
                || m == android.media.AudioManager.MODE_CALL_SCREENING;
    }

    /** A toggle we switched is still waiting to be put back. */
    static boolean pending(SharedPreferences p) {
        return p.getBoolean(F_MIC, false) || p.getBoolean(F_CAM, false) || !p.getString(P_OPS, "").isEmpty();
    }

    static boolean has(SharedPreferences p, String key, String pkg) {
        return pkg != null && AllowList.get(p, key).contains(pkg);
    }

    /** Mic and camera for the app now in front. Blocking (runs Shizuku commands). */
    static void onForeground(Context c, String pkg) {
        SharedPreferences p = Actions.prefs(c);
        boolean mic = blocked(c, p, 0, pkg) && !inCall(c), cam = blocked(c, p, 1, pkg);
        boolean micOurs = p.getBoolean(F_MIC, false), camOurs = p.getBoolean(F_CAM, false);
        boolean opsWork = (mic || cam) && pkg != null && !(hasOp(p, pkg, "RECORD_AUDIO") == mic && hasOp(p, pkg, "CAMERA") == cam);
        if (!mic && !cam && !micOurs && !camOurs && !opsWork && p.getString(P_OPS, "").isEmpty()) return;
        if (!Shell.waitForBinder(3000) || !Shell.hasPermission()) return;
        String name = pkg == null ? "" : AllowList.label(c, pkg);
        StringBuilder log = new StringBuilder(DateFormat.getDateTimeInstance().format(new Date()))
                .append("  BLOCKED APP ").append(pkg == null ? "" : name).append('\n');
        String micToast = "", camToast = "";
        // block: always re-check the real state (unlock may have switched it back); unblock: only what we did
        if (mic || micOurs) micToast = apply(p, log, MicCam.MIC, mic, F_MIC, name);
        if (cam || camOurs) camToast = apply(p, log, MicCam.CAM, cam, F_CAM, name);
        String toast = micToast + camToast;
        // then the per-app block, which also holds in the background and from the first moment next time
        reconcileOps(c, p);
        if (pkg != null) {
            if (mic) blockOp(p, pkg, "RECORD_AUDIO");
            if (cam) blockOp(p, pkg, "CAMERA");
        }
        if (!toast.isEmpty()) {
            boolean micChanged = !micToast.isEmpty(), camChanged = !camToast.isEmpty();
            String concise = micChanged && camChanged ? "🔇 Mic silenced · 📷 Camera blank"
                    : micChanged ? "🔇 Mic silenced" : "📷 Camera blank";
            String icons = micChanged && camChanged ? "🔇 📷⬛" : micChanged ? "🔇" : "📷⬛";
            Toaster.show(c, toast.trim(), concise, icons);
        }
        if (!toast.isEmpty() || log.indexOf("✗") >= 0 || log.indexOf("back on") >= 0)
            p.edit().putString(Actions.P_LAST, log.toString().trim()).apply();
    }

    // ---- per-app app-ops (saved original mode, put back when the app is no longer blocked) ----
    static final String P_OPS = "vb_ops"; // lines "pkg|OP|mode"

    private static boolean hasOp(SharedPreferences p, String pkg, String op) {
        for (String l : p.getString(P_OPS, "").split("\n")) if (l.startsWith(pkg + "|" + op + "|")) return true;
        return false;
    }

    private static void blockOp(SharedPreferences p, String pkg, String op) {
        if (hasOp(p, pkg, op)) { Shell.run("appops set --uid " + pkg + " " + op + " ignore"); return; } // re-assert
        String out = Shell.run("appops get " + pkg + " " + op).out;
        String mode = "default";
        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.startsWith("Uid mode: " + op + ":")) {
                mode = line.substring(("Uid mode: " + op + ":").length()).trim();
                int semi = mode.indexOf(';'); if (semi >= 0) mode = mode.substring(0, semi).trim();
            }
        }
        if (mode.equals("ignore")) mode = "foreground"; // never "restore" to blocked
        Shell.run("appops set --uid " + pkg + " " + op + " ignore");
        String all = p.getString(P_OPS, "");
        p.edit().putString(P_OPS, (all.isEmpty() ? "" : all + "\n") + pkg + "|" + op + "|" + mode).apply();
    }

    /** Puts back apps that are no longer blocked (list or mode changed, or in a phone call). */
    static void reconcileOps(Context c, SharedPreferences p) {
        String all = p.getString(P_OPS, "");
        if (all.isEmpty()) return;
        StringBuilder keep = new StringBuilder();
        for (String l : all.split("\n")) {
            String[] f = l.split("\\|");
            if (f.length != 3) continue;
            int idx = f[1].equals("RECORD_AUDIO") ? 0 : 1;
            boolean still = blocked(c, p, idx, f[0]) && !(idx == 0 && inCall(c));
            if (still) { if (keep.length() > 0) keep.append('\n'); keep.append(l); }
            else Shell.run("appops set --uid " + f[0] + " " + f[1] + " " + f[2]);
        }
        p.edit().putString(P_OPS, keep.toString()).apply();
    }

    private static String apply(SharedPreferences p, StringBuilder log, int sensor, boolean block, String flag, String app) {
        String t = sensor == MicCam.MIC ? "microphone" : "camera";
        String nice = sensor == MicCam.MIC ? "Microphone" : "Camera";
        int u = Process.myUid() / 100000;
        if (block) {
            Boolean already = Actions.sensorBlocked(sensor);
            if (already != null && already) return "";
            Shell.run("cmd sensor_privacy enable " + u + " " + t);
            // we switched it: always remember that, so it is switched back even if the read-back is unclear
            p.edit().putBoolean(flag, true).apply();
            Boolean now = Actions.sensorBlocked(sensor);
            if (now != null && !now) { log.append("✗ ").append(nice).append(" toggle — Android refused\n"); return ""; }
            log.append("✓ ").append(nice).append(" off for ").append(app).append('\n');
            return (sensor == MicCam.MIC ? "🔇 " + app + " hears silence\n" : "⬛ " + app + " sees a blank camera\n");
        } else {
            Shell.run("cmd sensor_privacy disable " + u + " " + t);
            p.edit().putBoolean(flag, false).apply();
            log.append("✓ ").append(nice).append(" back on (blocked app left)\n");
            return "";
        }
    }
}
