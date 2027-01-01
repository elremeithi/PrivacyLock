package com.privacylock;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lockdown / restore logic. Blocking: call off the main thread. */
final class Actions {
    static final String P_ENABLED = "enabled";
    static final String P_SSID = "home_ssid";
    static final String P_LOC = "do_location";
    static final String P_CAM = "do_camera";
    static final String P_MIC = "do_mic";
    static final String P_RESTORE = "restore_on_unlock";
    static final String P_CALLS = "mic_for_calls";
    static final String P_LAST = "last_log";
    // What the last lockdown actually switched off, so unlock restores only that.
    static final String S_LOC = "we_off_location", S_CAM = "we_off_camera", S_MIC = "we_off_mic";

    private Actions() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("cfg", Context.MODE_PRIVATE);
    }

    private static boolean ready(Context c, StringBuilder log) {
        if (!Shell.waitForBinder(6000)) { log.append("✗ Shizuku is not running"); Reminders.shizuku(c); return false; }
        if (!Shell.hasPermission()) { log.append("✗ Shizuku permission not granted (open Privacy Pilot and tap Grant)"); Reminders.shizuku(c); return false; }
        return true;
    }

    /** Home SSIDs, stored one per line. */
    static List<String> homeSsids(SharedPreferences p) { return ssids(p, P_SSID); }

    static List<String> ssids(SharedPreferences p, String key) {
        List<String> out = new ArrayList<>();
        for (String l : p.getString(key, "").split("\n")) if (!l.trim().isEmpty()) out.add(l.trim());
        return out;
    }

    static void setSsids(SharedPreferences p, String key, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String l : list) if (!l.trim().isEmpty()) sb.append(l.trim()).append('\n');
        p.edit().putString(key, sb.toString().trim()).apply();
    }

    private static final Pattern CONNECTED = Pattern.compile("connected to \"([^\"]*)\"");
    private static final Pattern SSID_FIELD = Pattern.compile("SSID: \"([^\"]*)\"");
    static volatile String lastWifiStatus = "";

    /** Current Wi-Fi name via Shizuku (works with location off), or null if not connected. Blocking. */
    static String currentSsid() {
        String out = Shell.run("cmd wifi status").out;
        lastWifiStatus = out;
        String s = firstSsid(out, CONNECTED);
        if (s == null) s = firstSsid(out, SSID_FIELD);
        if (s == null) s = firstSsid(Shell.run("dumpsys wifi | grep -m 3 'mWifiInfo'").out, SSID_FIELD);
        return s;
    }

    private static String firstSsid(String text, Pattern pat) {
        Matcher m = pat.matcher(text);
        while (m.find()) {
            String s = m.group(1).trim();
            if (!s.isEmpty() && !s.equalsIgnoreCase("<unknown ssid>")) return s;
        }
        return null;
    }

    /** SSID list match that ignores letter case and stray spaces. */
    static boolean ssidListed(List<String> list, String ssid) {
        if (ssid == null) return false;
        for (String l : list) if (l.trim().equalsIgnoreCase(ssid.trim())) return true;
        return false;
    }

    private static int user() { return Process.myUid() / 100000; }

    static String lockdown(Context c, boolean skipHomeCheck) {
        SharedPreferences p = prefs(c);
        StringBuilder log = head("LOCK");
        if (!ready(c, log)) return save(p, log);

        List<String> homes = homeSsids(p);
        if (!skipHomeCheck && !homes.isEmpty()) {
            String cur = currentSsid();
            if (cur == null || !ssidListed(homes, cur)) {
                log.append("• Not on a home Wi-Fi").append(cur == null ? "" : " (on \"" + cur + "\")").append(": nothing changed");
                return save(p, log);
            }
            log.append("• On home Wi-Fi \"").append(cur).append("\"\n");
        }

        SharedPreferences.Editor e = p.edit();
        if (p.getBoolean(P_LOC, true)) {
            if (Shell.run("cmd location is-location-enabled").out.contains("false")) {
                log.append("• Location already off\n");
            } else if (step(log, "Location off", "cmd location set-location-enabled false", "settings put secure location_mode 0")) {
                e.putBoolean(S_LOC, true);
            }
        }
        int u = user();
        if (p.getBoolean(P_CAM, true) && MicCam.block(c, MicCam.CAM, log)) e.putBoolean(S_CAM, true);
        if (p.getBoolean(P_MIC, true) && MicCam.block(c, MicCam.MIC, log)) e.putBoolean(S_MIC, true);
        e.apply();
        return save(p, log);
    }

    /** onlyOurs: restore only what a lockdown switched off (used on unlock). */
    static String restore(Context c, boolean onlyOurs) {
        SharedPreferences p = prefs(c);
        boolean loc = onlyOurs ? p.getBoolean(S_LOC, false) : p.getBoolean(P_LOC, true);
        boolean cam = onlyOurs ? p.getBoolean(S_CAM, false) : p.getBoolean(P_CAM, true);
        boolean mic = onlyOurs ? p.getBoolean(S_MIC, false) : p.getBoolean(P_MIC, true);
        if (!loc && !cam && !mic) return null; // nothing to do; keep last log as is

        StringBuilder log = head("UNLOCK");
        if (!ready(c, log)) return save(p, log);
        int u = user();
        SharedPreferences.Editor e = p.edit();
        if (cam && MicCam.unblock(c, MicCam.CAM, log, "")) e.remove(S_CAM);
        if (mic && MicCam.unblock(c, MicCam.MIC, log, "")) e.remove(S_MIC);
        if (loc && step(log, "Location on", "cmd location set-location-enabled true", "settings put secure location_mode 3")) e.remove(S_LOC);
        e.apply();
        return save(p, log);
    }

    /** A call is ringing or active: turn the mic on (works on the lock screen). Returns true if it ran OK. */
    static boolean micForCall(Context c) {
        SharedPreferences p = prefs(c);
        StringBuilder log = head("CALL");
        if (!ready(c, log)) { save(p, log); return false; }
        boolean ok = MicCam.unblock(c, MicCam.MIC, log, " for the call");
        if (ok) Toaster.show(c, "🎤 Call ringing: microphone access given", "🎤 Mic on for call", "🎤📞");
        else Toaster.showError(c, "✗ Call ringing: couldn't turn the microphone on");
        save(p, log);
        return ok;
    }

    /** Call ended while the phone is still locked: block the mic again (unlock turns it back on as usual). */
    static void micAfterCall(Context c) {
        SharedPreferences p = prefs(c);
        StringBuilder log = head("CALL ENDED");
        if (!ready(c, log)) { save(p, log); return; }
        log.append("• Phone still locked: blocking the microphone again\n");
        if (MicCam.block(c, MicCam.MIC, log)) p.edit().putBoolean(S_MIC, true).apply();
        save(p, log);
    }

    private static StringBuilder head(String what) {
        return new StringBuilder(DateFormat.getDateTimeInstance().format(new Date())).append("  ").append(what).append('\n');
    }

    /**
     * Blocked state of the mic (sensor 1) or camera (sensor 2) toggle, read back from the system,
     * or null if unknown. Android silently ignores changes while the phone is locked, so we check.
     */
    static Boolean sensorBlocked(int sensor) {
        String out = Shell.run("dumpsys sensor_privacy").out;
        int i = out.indexOf("sensor=" + sensor);
        if (i < 0) return null;
        int j = out.indexOf("state_type=", i);
        if (j < 0) return null;
        char c = out.charAt(j + "state_type=".length());
        return c == '1' ? Boolean.TRUE : c == '2' ? Boolean.FALSE : null;
    }

    static boolean step(StringBuilder log, String label, String cmd, String fallback) {
        Shell.Result r = Shell.run(cmd);
        // mic/camera toggles: confirm the change really happened
        if (r.ok() && cmd.startsWith("cmd sensor_privacy ")) {
            int sensor = cmd.endsWith("microphone") ? 1 : 2;
            boolean wantBlocked = cmd.contains(" enable ");
            Boolean now = sensorBlocked(sensor);
            if (now != null && now != wantBlocked) {
                log.append("✗ ").append(label).append(" — Android refused: the phone was already locked\n");
                return false;
            }
        }
        if (!r.ok() && fallback != null) r = Shell.run(fallback);
        log.append(r.ok() ? "✓ " : "✗ ").append(label);
        if (!r.ok() && !r.out.isEmpty()) log.append(" — ").append(r.out.split("\n")[0]);
        log.append('\n');
        return r.ok();
    }

    private static String save(SharedPreferences p, StringBuilder log) {
        String s = log.toString().trim();
        p.edit().putString(P_LAST, s).apply();
        return s;
    }
}
