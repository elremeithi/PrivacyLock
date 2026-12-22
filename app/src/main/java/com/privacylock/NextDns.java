package com.privacylock;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Reads the NextDNS query log and maps the domains to IPs on the phone, so the
 * connection log can show which domain each app connected to.
 */
final class NextDns {
    static final String P_KEY = "nextdns_key";
    static final String P_PROFILE = "nextdns_profile";   // empty = from the ADNS hostname
    static final String P_DEVICE = "nextdns_device";     // empty = from the ADNS hostname
    static final String P_ONLY_DEVICE = "nextdns_only_device";
    static final String P_STATUS = "nextdns_status";
    private static final String S_CURSOR_TS = "nextdns_last_ts";

    // Domains resolved recently: don't look them up again (our lookup would show up in NextDNS too).
    private static final Map<String, Long> recent = new HashMap<>();

    // Built-in defaults, used until changed in the dialog. The key comes from local.properties
    // (nextdns.key=...) at build time, so it never lands in the repository. Empty = enter it in the app.
    private static final String DEFAULT_KEY = BuildConfig.NEXTDNS_KEY;
    private static final String DEFAULT_PROFILE = "3bfeb2";

    private NextDns() {}

    static boolean isDefaultKey(SharedPreferences p) {
        return !DEFAULT_KEY.isEmpty() && DEFAULT_KEY.equals(p.getString(P_KEY, "").trim());
    }

    /** Puts the built-in key and profile back (clears custom device name). */
    static void resetToDefaults(Context c) {
        Actions.prefs(c).edit().putString(P_KEY, DEFAULT_KEY).putString(P_PROFILE, DEFAULT_PROFILE).putString(P_DEVICE, "").apply();
    }

    /** Fills in the built-in key and profile the first time. */
    static void ensureDefaults(Context c) {
        SharedPreferences p = Actions.prefs(c);
        if (!p.contains(P_KEY)) p.edit().putString(P_KEY, DEFAULT_KEY).putString(P_PROFILE, DEFAULT_PROFILE).apply();
    }

    static boolean configured(SharedPreferences p) {
        return !p.getString(P_KEY, "").trim().isEmpty() && !profile(p).isEmpty();
    }

    /** The ADNS hostname, e.g. "Pixel--8-abc123.dns.nextdns.io" (from the Ads tab or current Private DNS). */
    private static String hostname(SharedPreferences p) {
        String h = p.getString(AdRules.P_HOST, "").trim();
        if (h.isEmpty()) h = p.getString("nextdns_seen_host", "");
        return h.toLowerCase(Locale.ROOT);
    }

    static String profile(SharedPreferences p) {
        String id = p.getString(P_PROFILE, "").trim();
        if (!id.isEmpty()) return id;
        String h = hostname(p);
        if (!h.endsWith(".dns.nextdns.io")) return "";
        String first = h.substring(0, h.indexOf('.'));
        return first.contains("-") ? first.substring(first.lastIndexOf('-') + 1) : first;
    }

    static String device(SharedPreferences p) {
        String d = p.getString(P_DEVICE, "").trim();
        if (!d.isEmpty()) return d;
        String h = hostname(p);
        if (!h.endsWith(".dns.nextdns.io")) return "";
        String first = h.substring(0, h.indexOf('.'));
        if (!first.contains("-")) return "";
        return first.substring(0, first.lastIndexOf('-')).replace("--", " ");
    }

    /** Remembers the hostname Private DNS currently uses (read through Shizuku), for profile auto-detection. */
    static void learnHostname(Context c) {
        String h = AdRules.readSystemHost();
        if (h != null) Actions.prefs(c).edit().putString("nextdns_seen_host", h).apply();
    }

    /** Fetches new log entries and stores IP → domain. Blocking. Returns a status line. */
    static String sync(Context c) {
        SharedPreferences p = Actions.prefs(c);
        if (hostname(p).isEmpty() && Shell.hasPermission()) learnHostname(c);
        if (!configured(p)) return status(p, "NextDNS not set up: add your API key");
        String profile = profile(p), dev = device(p);
        boolean onlyDev = p.getBoolean(P_ONLY_DEVICE, true) && !dev.isEmpty();
        long from = Math.max(p.getLong(S_CURSOR_TS, 0), System.currentTimeMillis() - 10 * 60_000);
        LogDb db = LogDb.get(c);
        int added = 0;
        long newest = from;
        String cursor = null;
        try {
            for (int page = 0; page < 10; page++) {
                String url = "https://api.nextdns.io/profiles/" + URLEncoder.encode(profile, "UTF-8") + "/logs?sort=asc&limit=500&from=" + URLEncoder.encode(iso(from + 1), "UTF-8")
                        + (cursor != null ? "&cursor=" + URLEncoder.encode(cursor, "UTF-8") : "");
                JSONObject res = get(url, p.getString(P_KEY, "").trim());
                JSONArray data = res.optJSONArray("data");
                if (data == null) break;
                for (int i = 0; i < data.length(); i++) {
                    JSONObject e = data.getJSONObject(i);
                    long ts = parseTime(e.optString("timestamp"));
                    if (ts > newest) newest = ts;
                    if ("blocked".equals(e.optString("status"))) continue; // no connection follows a blocked lookup
                    if (onlyDev) {
                        JSONObject d = e.optJSONObject("device");
                        String name = d == null ? "" : d.optString("name");
                        if (!name.equalsIgnoreCase(dev)) continue;
                    }
                    String domain = e.optString("domain").toLowerCase(Locale.ROOT);
                    if (domain.isEmpty()) continue;
                    added += resolve(db, domain, ts);
                }
                JSONObject meta = res.optJSONObject("meta");
                JSONObject pag = meta == null ? null : meta.optJSONObject("pagination");
                cursor = pag == null || pag.isNull("cursor") ? null : pag.optString("cursor", null);
                if (cursor == null || data.length() == 0) break;
            }
        } catch (Exception e) {
            if (looksLikeNoNetwork(e.getMessage()) && Boolean.FALSE.equals(NetCheck.test(c))) Reminders.network(c);
            return status(p, "✗ NextDNS: " + explain(e));
        }
        p.edit().putLong(S_CURSOR_TS, newest).apply();
        return status(p, "✓ NextDNS profile " + profile + (onlyDev ? ", device \"" + dev + "\"" : "") + " · synced "
                + new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(System.currentTimeMillis()));
    }

    /** Looks the domain up on the phone (normally answered from Android's DNS cache, same IPs the app got). */
    private static int resolve(LogDb db, String domain, long ts) {
        long now = System.currentTimeMillis();
        synchronized (recent) {
            Long t = recent.get(domain);
            if (t != null && now - t < 10 * 60_000) {
                return 0;
            }
            recent.put(domain, now);
            if (recent.size() > 5000) {
                for (Iterator<Long> it = recent.values().iterator(); it.hasNext(); ) if (now - it.next() > 10 * 60_000) it.remove();
            }
        }
        int n = 0;
        try {
            for (InetAddress a : InetAddress.getAllByName(domain)) {
                if (a.isAnyLocalAddress() || a.isLoopbackAddress()) continue; // blocked answers (0.0.0.0)
                db.addDns(a.getHostAddress(), domain, ts);
                n++;
            }
        } catch (Exception ignored) {}
        return n;
    }

    /** Checks the key and profile. Blocking. */
    static String test(Context c) {
        SharedPreferences p = Actions.prefs(c);
        if (hostname(p).isEmpty() && Shell.hasPermission()) learnHostname(c);
        if (!configured(p)) return "Add your API key. Profile: " + (profile(p).isEmpty() ? "not found, enter it" : profile(p));
        try {
            JSONObject res = get("https://api.nextdns.io/profiles/" + URLEncoder.encode(profile(p), "UTF-8") + "/logs?limit=10",
                    p.getString(P_KEY, "").trim());
            if (res.has("data")) status(p, "✓ NextDNS connected");
            return res.has("data") ? "✓ Connected to NextDNS profile " + profile(p)
                    + (device(p).isEmpty() ? "" : "\nDevice: " + device(p)) : "✗ Unexpected answer: " + res;
        } catch (Exception e) {
            String m = "✗ " + explain(e);
            status(p, m);
            return m;
        }
    }

    private static JSONObject get(String url, String key) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15_000);
        con.setReadTimeout(30_000);
        con.setRequestProperty("X-Api-Key", key);
        con.setRequestProperty("Accept", "application/json");
        int code = con.getResponseCode();
        InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
            in.close();
        }
        String body = bo.toString("UTF-8");
        if (code == 401 || code == 403) throw new Exception("API key not accepted (HTTP " + code + ")");
        if (code == 404) throw new Exception("Profile not found (HTTP 404)");
        if (code >= 400) throw new Exception("HTTP " + code + " " + body);
        return new JSONObject(body);
    }

    private static String iso(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(ms);
    }

    private static long parseTime(String iso) {
        try {
            // e.g. 2026-12-20T06:31:42.123Z
            SimpleDateFormat f = new SimpleDateFormat(iso.contains(".") ? "yyyy-MM-dd'T'HH:mm:ss.SSSX" : "yyyy-MM-dd'T'HH:mm:ssX", Locale.ROOT);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.parse(iso).getTime();
        } catch (Exception e) {
            return System.currentTimeMillis();
        }
    }

    /** True for errors that mean the app has no network (GrapheneOS Network permission off). */
    static boolean looksLikeNoNetwork(String msg) {
        return msg != null && (msg.contains("Unable to resolve host") || msg.contains("EPERM") || msg.contains("Permission denied"));
    }

    private static String explain(Exception e) {
        String m = String.valueOf(e.getMessage());
        return looksLikeNoNetwork(m)
                ? m + "\n\nPrivacy Lock has no network access. Allow it: Settings → Apps → Privacy Lock → Permissions → Network."
                : m;
    }

    private static String status(SharedPreferences p, String s) {
        p.edit().putString(P_STATUS, s).apply();
        return s;
    }
}
