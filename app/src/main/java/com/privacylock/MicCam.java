package com.privacylock;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The ways to block the microphone and camera. Chosen in the Lock tab.
 *  0 System toggles: the Quick Settings mic/camera toggles. Android refuses changes while the phone is locked.
 *  1 Per-app block: app-ops RECORD_AUDIO / CAMERA set to "ignore" for every app (except allowed apps). Works while locked.
 *  2 Both: toggles when Android allows it, per-app block always.
 *  3 Revoke permissions: removes the Microphone / Camera permission from apps, grants it back later.
 * Whatever was done is remembered, so unblocking always undoes it, even after switching method.
 */
final class MicCam {
    static final String P_METHOD = "mc_method";
    static final String[] METHODS = {
            "System toggles (Quick Settings)",
            "Per-app block (works while locked)",
            "System toggles + per-app block",
            "Revoke app permissions (strongest)"};
    static final String[] DESCRIPTIONS = {
            "Uses the mic/camera toggles in Quick Settings. Android refuses to change them once the phone is locked, so blocking only works if it happens before the lock kicks in (turn off \"Power button instantly locks\" and use a short lock delay), and a ringing call can't unblock the mic while locked.",
            "Tells Android to give every app silence instead of the mic, and no camera, using app permissions underneath (app-ops). Works while locked, and normal phone calls are not affected. Your allowed apps are skipped. The Quick Settings toggles don't change.",
            "Both: the Quick Settings toggles when Android allows it, plus the per-app block which always works.",
            "Takes the Microphone and Camera permissions away from apps that have them, and gives them back when unblocking. Strongest, but Android closes those apps when their permission is taken away. Your allowed apps are skipped."};

    static final int MIC = 1, CAM = 2;

    private MicCam() {}

    static int method(SharedPreferences p) { return p.getInt(P_METHOD, 0); }

    private static String toggleName(int s) { return s == MIC ? "microphone" : "camera"; }
    private static String op(int s) { return s == MIC ? "RECORD_AUDIO" : "CAMERA"; }
    private static String perm(int s) { return s == MIC ? "android.permission.RECORD_AUDIO" : "android.permission.CAMERA"; }
    private static String label(int s) { return s == MIC ? "Microphone" : "Camera"; }
    private static String allowKey(int s) { return s == MIC ? AllowList.P_MIC : AllowList.P_CAM; }
    private static String savedOpsKey(int s) { return "mc_saved_ops_" + op(s); }
    private static String savedRevKey(int s) { return "mc_saved_rev_" + op(s); }
    private static int user() { return Process.myUid() / 100000; }

    /** Blocks one sensor with the chosen method. Returns true if at least one method took effect. */
    static boolean block(Context c, int sensor, StringBuilder log) {
        SharedPreferences p = Actions.prefs(c);
        int m = method(p);
        boolean ok = false;
        if (m == 0 || m == 2)
            ok |= Actions.step(log, label(sensor) + " off (system toggle)", "cmd sensor_privacy enable " + user() + " " + toggleName(sensor), null);
        if (m == 1 || m == 2) ok |= blockOps(c, sensor, log);
        if (m == 3) ok |= revoke(c, sensor, log);
        return ok;
    }

    /** Undoes every kind of block on one sensor. Returns true if nothing is left blocked by us. */
    static boolean unblock(Context c, int sensor, StringBuilder log, String why) {
        SharedPreferences p = Actions.prefs(c);
        int m = method(p);
        boolean ok = true;
        if (m == 0 || m == 2 || Boolean.TRUE.equals(Actions.sensorBlocked(sensor)))
            ok &= Actions.step(log, label(sensor) + " on (system toggle)" + why, "cmd sensor_privacy disable " + user() + " " + toggleName(sensor), null);
        ok &= restoreOps(c, sensor, log, null);
        ok &= regrant(c, sensor, log, null);
        return ok;
    }

    /** Lets one app use the sensor again (allowed app opened). */
    static void unblockApp(Context c, int sensor, String pkg, StringBuilder log) {
        int m = method(Actions.prefs(c));
        if (m == 0 || m == 2)
            Actions.step(log, label(sensor) + " on (system toggle)", "cmd sensor_privacy disable " + user() + " " + toggleName(sensor), null);
        restoreOps(c, sensor, log, pkg);
        regrant(c, sensor, log, pkg);
    }

    // ---------------- per-app block (app-ops) ----------------
    private static boolean blockOps(Context c, int sensor, StringBuilder log) {
        SharedPreferences p = Actions.prefs(c);
        Map<String, String> saved = load(p, savedOpsKey(sensor));
        List<String> pkgs = targets(c, sensor, false);
        pkgs.removeAll(saved.keySet()); // already blocked by us: keep the original mode we saved
        if (!pkgs.isEmpty()) {
            // remember each app's current mode so it can be put back exactly
            StringBuilder get = new StringBuilder();
            for (String pk : pkgs) get.append("echo '#").append(pk).append("'; appops get ").append(pk).append(' ').append(op(sensor)).append(";\n");
            String out = Shell.run(get.toString()).out;
            String cur = null;
            Map<String, String> before = new LinkedHashMap<>();
            for (String line : out.split("\n")) {
                line = line.trim();
                if (line.startsWith("#")) { cur = line.substring(1); before.put(cur, "default"); }
                else if (cur != null && line.startsWith("Uid mode: " + op(sensor) + ":")) {
                    // permission-backed ops are enforced per app id ("uid mode"), so that's what we save and set
                    String mode = line.substring(("Uid mode: " + op(sensor)).length() + 1).trim();
                    int semi = mode.indexOf(';');
                    before.put(cur, (semi >= 0 ? mode.substring(0, semi) : mode).trim());
                }
            }
            StringBuilder set = new StringBuilder();
            for (String pk : before.keySet()) set.append("appops set --uid ").append(pk).append(' ').append(op(sensor)).append(" ignore;\n");
            Shell.Result r = Shell.run(set.toString());
            if (r.out.toLowerCase().contains("error") || r.out.toLowerCase().contains("exception")) {
                log.append("✗ ").append(label(sensor)).append(" per-app block — ").append(r.out.split("\n")[0]).append('\n');
                return false;
            }
            saved.putAll(before);
            save(p, savedOpsKey(sensor), saved);
        }
        log.append("✓ ").append(label(sensor)).append(" blocked for ").append(saved.size()).append(" apps (per-app)\n");
        return true;
    }

    /** Puts saved app-ops back (all apps, or only one). */
    private static boolean restoreOps(Context c, int sensor, StringBuilder log, String onlyPkg) {
        SharedPreferences p = Actions.prefs(c);
        Map<String, String> saved = load(p, savedOpsKey(sensor));
        if (saved.isEmpty()) return true;
        StringBuilder set = new StringBuilder();
        List<String> done = new ArrayList<>();
        for (Map.Entry<String, String> e : saved.entrySet()) {
            if (onlyPkg != null && !onlyPkg.equals(e.getKey())) continue;
            set.append("appops set --uid ").append(e.getKey()).append(' ').append(op(sensor)).append(' ').append(e.getValue()).append(";\n");
            done.add(e.getKey());
        }
        if (done.isEmpty()) return true;
        Shell.Result r = Shell.run(set.toString());
        boolean ok = !r.out.toLowerCase().contains("exception");
        if (ok) { for (String k : done) saved.remove(k); save(p, savedOpsKey(sensor), saved); }
        log.append(ok ? "✓ " : "✗ ").append(label(sensor)).append(" unblocked for ").append(done.size()).append(done.size() == 1 ? " app" : " apps").append(" (per-app)\n");
        return ok;
    }

    // ---------------- revoke permissions ----------------
    private static boolean revoke(Context c, int sensor, StringBuilder log) {
        SharedPreferences p = Actions.prefs(c);
        Map<String, String> saved = load(p, savedRevKey(sensor));
        List<String> pkgs = targets(c, sensor, true); // only apps that have it granted right now
        pkgs.removeAll(saved.keySet());
        if (!pkgs.isEmpty()) {
            StringBuilder cmd = new StringBuilder();
            for (String pk : pkgs) cmd.append("pm revoke ").append(pk).append(' ').append(perm(sensor)).append(" 2>&1 && echo 'OK ").append(pk).append("';\n");
            String out = Shell.run(cmd.toString()).out;
            for (String line : out.split("\n")) if (line.startsWith("OK ")) saved.put(line.substring(3).trim(), "1");
            save(p, savedRevKey(sensor), saved);
        }
        log.append(saved.isEmpty() ? "• " : "✓ ").append(label(sensor)).append(" permission removed from ").append(saved.size()).append(" apps\n");
        return true;
    }

    private static boolean regrant(Context c, int sensor, StringBuilder log, String onlyPkg) {
        SharedPreferences p = Actions.prefs(c);
        Map<String, String> saved = load(p, savedRevKey(sensor));
        if (saved.isEmpty()) return true;
        StringBuilder cmd = new StringBuilder();
        List<String> done = new ArrayList<>();
        for (String pk : saved.keySet()) {
            if (onlyPkg != null && !onlyPkg.equals(pk)) continue;
            cmd.append("pm grant ").append(pk).append(' ').append(perm(sensor)).append(";\n");
            done.add(pk);
        }
        if (done.isEmpty()) return true;
        Shell.run(cmd.toString());
        for (String k : done) saved.remove(k);
        save(p, savedRevKey(sensor), saved);
        log.append("✓ ").append(label(sensor)).append(" permission given back to ").append(done.size()).append(done.size() == 1 ? " app\n" : " apps\n");
        return true;
    }

    // ---------------- helpers ----------------
    /** Apps that ask for the mic/camera permission, minus this app and the allowed apps. */
    private static List<String> targets(Context c, int sensor, boolean grantedOnly) {
        PackageManager pm = c.getPackageManager();
        Set<String> allowed = AllowList.get(Actions.prefs(c), allowKey(sensor));
        List<String> out = new ArrayList<>();
        for (PackageInfo pi : pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)) {
            if (pi.requestedPermissions == null || pi.packageName.equals(c.getPackageName()) || allowed.contains(pi.packageName)) continue;
            for (int i = 0; i < pi.requestedPermissions.length; i++) {
                if (!perm(sensor).equals(pi.requestedPermissions[i])) continue;
                boolean granted = (pi.requestedPermissionsFlags[i] & PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0;
                if (!grantedOnly || granted) out.add(pi.packageName);
                break;
            }
        }
        return out;
    }

    private static Map<String, String> load(SharedPreferences p, String key) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String l : p.getString(key, "").split("\n")) {
            int i = l.indexOf('=');
            if (i > 0) m.put(l.substring(0, i), l.substring(i + 1));
        }
        return m;
    }

    private static void save(SharedPreferences p, String key, Map<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        p.edit().putString(key, sb.toString()).commit();
    }

    /** How many apps are currently blocked by us (for the Status tab). */
    static int blockedCount(SharedPreferences p, int sensor) {
        return load(p, savedOpsKey(sensor)).size() + load(p, savedRevKey(sensor)).size();
    }
}
