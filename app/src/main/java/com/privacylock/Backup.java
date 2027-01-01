package com.privacylock;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Saves all settings to a JSON file you pick, and loads them back. Live state (what is blocked right now) is left out. */
final class Backup {
    private Backup() {}

    private static final String[] SKIP_PREFIX = {"we_off_", "vb_mic_on", "vb_cam_on", "vb_ops", "mc_saved_", "ads_", "netlog_", "nextdns_",
            "last_log", "fake_last_log", "net_reminder_ts", "remind_", "tab2"};

    private static boolean skip(String k) {
        for (String s : SKIP_PREFIX) if (k.startsWith(s)) return true;
        return false;
    }

    static String fileName() {
        return "PrivacyPilot-backup-" + new java.text.SimpleDateFormat("yyyy-MM-dd_HHmm", java.util.Locale.US).format(new java.util.Date()) + ".json";
    }

    /** Writes the backup. Returns a short result message. */
    static String save(Context c, Uri uri) {
        try {
            JSONObject items = new JSONObject();
            int n = 0;
            for (Map.Entry<String, ?> e : Actions.prefs(c).getAll().entrySet()) {
                if (skip(e.getKey()) || e.getValue() == null) continue;
                Object v = e.getValue();
                JSONObject o = new JSONObject();
                if (v instanceof Boolean) o.put("t", "b");
                else if (v instanceof Integer) o.put("t", "i");
                else if (v instanceof Long) o.put("t", "l");
                else if (v instanceof Float) o.put("t", "f");
                else if (v instanceof String) o.put("t", "s");
                else if (v instanceof Set) { o.put("t", "ss"); v = new JSONArray((Set<?>) v); }
                else continue;
                o.put("v", v instanceof Float ? (double) (Float) v : v);
                items.put(e.getKey(), o);
                n++;
            }
            JSONObject root = new JSONObject();
            root.put("app", "com.privacylock");
            root.put("format", 1);
            root.put("created", new java.util.Date().toString());
            root.put("settings", items);
            byte[] bytes = root.toString(2).getBytes(StandardCharsets.UTF_8);
            OutputStream out;
            try { out = c.getContentResolver().openOutputStream(uri, "wt"); }
            catch (Exception e) { out = c.getContentResolver().openOutputStream(uri, "w"); } // some file providers don't know "wt"
            try (OutputStream o = out) { o.write(bytes); }
            return "✓ Backed up " + n + " settings";
        } catch (Exception e) {
            return "✗ Backup failed: " + e.getMessage();
        }
    }

    /** Reads a backup and replaces the current settings with it. Returns a short result message. */
    static String restore(Context c, Uri uri) {
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (InputStream in = c.getContentResolver().openInputStream(uri)) {
                byte[] b = new byte[8192];
                int r;
                while ((r = in.read(b)) > 0) buf.write(b, 0, r);
            }
            JSONObject root = new JSONObject(buf.toString("UTF-8"));
            if (!"com.privacylock".equals(root.optString("app"))) return "✗ That file isn't a Privacy Pilot backup";
            if (root.optInt("format", -1) != 1) return "✗ Unsupported backup version";
            JSONObject items = root.getJSONObject("settings");
            SharedPreferences p = Actions.prefs(c);
            SharedPreferences.Editor ed = p.edit();
            // drop current settings (but keep live state, so anything blocked now can still be put back)
            for (String k : p.getAll().keySet()) if (!skip(k)) ed.remove(k);
            int n = 0;
            for (Iterator<String> it = items.keys(); it.hasNext(); ) {
                String k = it.next();
                if (skip(k)) continue;
                JSONObject o = items.getJSONObject(k);
                switch (o.getString("t")) {
                    case "b": ed.putBoolean(k, o.getBoolean("v")); break;
                    case "i": ed.putInt(k, o.getInt("v")); break;
                    case "l": ed.putLong(k, o.getLong("v")); break;
                    case "f": ed.putFloat(k, (float) o.getDouble("v")); break;
                    case "s": ed.putString(k, o.getString("v")); break;
                    case "ss": {
                        JSONArray a = o.getJSONArray("v");
                        java.util.HashSet<String> set = new java.util.HashSet<>();
                        for (int i = 0; i < a.length(); i++) set.add(a.getString(i));
                        ed.putStringSet(k, set);
                        break;
                    }
                    default: continue;
                }
                n++;
            }
            if (n == 0) return "✗ No supported settings in this backup";
            if (!ed.commit()) return "✗ Could not save restored settings";
            WatchService.sync(c);
            VbWidget.updateAll(c);
            return "✓ Restored " + n + " settings";
        } catch (Exception e) {
            return "✗ Restore failed: " + e.getMessage();
        }
    }
}
