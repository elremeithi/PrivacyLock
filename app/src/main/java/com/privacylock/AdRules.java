package com.privacylock;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import java.text.DateFormat;
import java.util.Date;

/**
 * Switches ADNS ad blocking by network. ADNS counts as "on" when Android's Private DNS
 * is set to its hostname, and it watches that setting, so its app and tile follow along.
 */
final class AdRules {
    static final String P_ENABLED = "ads_enabled";
    static final String P_SSIDS = "ads_ssids";
    static final String P_MOBILE = "ads_rule_mobile";
    static final String P_LISTED = "ads_rule_listed_wifi";
    static final String P_OTHER = "ads_rule_other_wifi";
    static final String P_HOST = "ads_host";
    static final String P_OFF_MODE = "ads_off_mode"; // "opportunistic" (Automatic) or "off"
    static final String P_LAST = "ads_last_log";
    private static final String S_APPLIED = "ads_last_applied"; // network key we last acted on

    static final int LEAVE = 0, BLOCK = 1, ALLOW = 2, MYDNS = 3;
    static final String[] LABELS = {"Leave as is", "NextDNS (ADNS)", "Off / Automatic", "Selected DNS provider", "AdGuard", "Cloudflare DNS", "Quad9", "DNSforge", "HaGeZi DNS"};
    static final int FIRST_PROVIDER_RULE = 4;
    static final String P_HOST2 = "ads_host2";
    static final String P_PROVIDER = "ads_provider";
    static final String[] PROVIDERS = {"Custom DNS", "AdGuard", "Cloudflare DNS",
            "Quad9", "DNSforge", "HaGeZi DNS"};
    static final String[] PROVIDER_HOSTS = {"", "dns.adguard-dns.com",
            "one.one.one.one", "dns.quad9.net", "dnsforge.de", "root.hagezi.org"};

    static int providerIndex(SharedPreferences p) {
        int index = p.getInt(P_PROVIDER, 0);
        return index >= 0 && index < PROVIDERS.length ? index : 0;
    }
    static final String DEFAULT_HOST2 = "dns.alremeithi.cloud";

    /** Accepts a hostname or a DoH URL (https://host/dns-query) and returns just the hostname. */
    static String cleanHost(String s) {
        s = s == null ? "" : s.trim();
        s = s.replaceFirst("(?i)^[a-z]+://", "");
        int i = s.indexOf('/'); if (i >= 0) s = s.substring(0, i);
        i = s.indexOf(':'); if (i >= 0) s = s.substring(0, i);
        return s.replace("'", "").trim();
    }

    static String myDnsHost(SharedPreferences p) {
        int index = providerIndex(p);
        if (index != 0) return PROVIDER_HOSTS[index];
        String h = cleanHost(p.getString(P_HOST2, DEFAULT_HOST2));
        return h.isEmpty() ? DEFAULT_HOST2 : h;
    }

    static String hostForProviderRule(SharedPreferences p, int rule) {
        if (rule == MYDNS) return myDnsHost(p);
        int provider = rule - FIRST_PROVIDER_RULE + 1;
        return provider >= 1 && provider < PROVIDER_HOSTS.length ? PROVIDER_HOSTS[provider] : null;
    }

    /** Switches Private DNS to what the rule says, checking it stuck. Blocking. */
    static boolean runRule(SharedPreferences p, int rule, StringBuilder log) {
        if (rule == LEAVE) { log.append("• Nothing changed"); return true; }
        String want, cmd;
        String expectedHost = null;
        if (rule == BLOCK || rule == MYDNS || (rule >= FIRST_PROVIDER_RULE && rule < LABELS.length)) {
            String host;
            if (rule != BLOCK) host = hostForProviderRule(p, rule);
            else {
                host = cleanHost(p.getString(P_HOST, ""));
                if (host.isEmpty()) {
                    String cur = cleanHost(Shell.run("settings get global private_dns_specifier").out);
                    if (!cur.isEmpty() && !cur.equals("null") && !cur.equalsIgnoreCase(myDnsHost(p))) {
                        host = cur;
                        p.edit().putString(P_HOST, host).apply(); // remember ADNS's host for next time
                    }
                }
                if (host.isEmpty()) {
                    log.append("✗ No ADNS hostname known: open the Ads tab and tap \"Copy from ADNS\"");
                    return false;
                }
            }
            expectedHost = host;
            want = "hostname";
            cmd = "settings put global private_dns_specifier '" + host + "' && settings put global private_dns_mode hostname";
            Shell.Result r = Shell.run(cmd);
            if (!r.ok()) { log.append("✗ Could not switch: ").append(r.out); return false; }
            log.append("✓ ").append(rule == BLOCK ? "NextDNS / ADNS" : rule == MYDNS ? PROVIDERS[providerIndex(p)] : LABELS[rule]).append(" on (").append(host).append(")");
        } else if (rule == ALLOW) {
            want = p.getString(P_OFF_MODE, "opportunistic");
            cmd = "settings put global private_dns_mode " + want;
            Shell.Result r = Shell.run(cmd);
            if (!r.ok()) { log.append("✗ Could not turn off: ").append(r.out); return false; }
            log.append("✓ Ad blocking off (Private DNS: ").append(want.equals("off") ? "Off" : "Automatic").append(")");
        } else {
            log.append("✗ Unknown DNS rule");
            return false;
        }
        return verify(log, want, expectedHost, cmd);
    }

    /** Manual switch from the app (sticks until the network changes). Blocking. */
    static String switchNow(Context c, int rule) {
        SharedPreferences p = Actions.prefs(c);
        StringBuilder log = new StringBuilder(DateFormat.getDateTimeInstance().format(new Date())).append("  MANUAL\n");
        if (!Shell.waitForBinder(6000) || !Shell.hasPermission()) return save(p, log.append("✗ Shizuku not running or permission not granted"));
        runRule(p, rule, log);
        return save(p, log);
    }

    static final String RETRY = "\u0000retry";

    private AdRules() {}

    static volatile Network lastNet;

    /**
     * Describes the current connection: "mobile", "wifi:<ssid>", "wifi:?" or "none". Blocking.
     * Looks at the real Wi-Fi / mobile networks, not the default one (which is the VPN when one is on).
     */
    static String currentNetwork(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network wifi = null, cell = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = n;
            else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) cell = n;
        }
        if (wifi != null) {
            lastNet = wifi;
            String ssid = Actions.currentSsid();
            return "wifi:" + (ssid == null ? "?" : ssid);
        }
        lastNet = cell;
        return cell != null ? "mobile" : "none";
    }

    /**
     * Applies the rule for the current network. With force=false it only acts when the network
     * changed since the last time, so a manual toggle in ADNS sticks until you switch networks.
     */
    static String apply(Context c, boolean force) {
        SharedPreferences p = Actions.prefs(c);
        StringBuilder log = new StringBuilder(DateFormat.getDateTimeInstance().format(new Date())).append('\n');
        if (!Shell.waitForBinder(6000) || !Shell.hasPermission()) {
            Reminders.shizuku(c);
            return save(p, log.append("✗ Shizuku not running or permission not granted"));
        }
        String net = currentNetwork(c);
        if (net.equals("wifi:?")) {
            // Wi-Fi is still connecting / name not readable yet: don't guess "other Wi-Fi", try again shortly
            p.edit().putString(S_APPLIED, "").apply();
            String raw = Actions.lastWifiStatus.trim();
            if (raw.length() > 300) raw = raw.substring(0, 300);
            save(p, log.append("• Wi-Fi connected but its name can't be read yet — checking again…\n  (Android said: ")
                    .append(raw.replace('\n', ' ')).append(")"));
            return RETRY;
        }
        // Each new connection counts, even to the same Wi-Fi again
        String key = net + "#" + lastNet;
        if (!force && key.equals(p.getString(S_APPLIED, ""))) return null;

        int rule;
        String where;
        if (net.equals("mobile")) { rule = p.getInt(P_MOBILE, BLOCK); where = "Mobile data"; }
        else if (net.startsWith("wifi:")) {
            String ssid = net.substring(5);
            boolean listed = Actions.ssidListed(Actions.ssids(p, P_SSIDS), ssid);
            rule = p.getInt(listed ? P_LISTED : P_OTHER, listed ? ALLOW : BLOCK);
            where = (listed ? "Listed Wi-Fi \"" : "Other Wi-Fi \"") + ssid + "\"";
        } else {
            // No connection: remember nothing so reconnecting re-applies.
            p.edit().putString(S_APPLIED, "").apply();
            return null;
        }
        log.append("• ").append(where).append(" → ").append(LABELS[rule]).append('\n');

        boolean ok = runRule(p, rule, log);
        if (ok) p.edit().putString(S_APPLIED, key).apply();
        return save(p, log);
    }

    /** Reads Private DNS back a moment later; if something (e.g. ADNS) flipped it back, sets it again. */
    private static boolean verify(StringBuilder log, String want, String expectedHost, String fix) {
        for (int i = 0; i < 3; i++) {
            try { Thread.sleep(i == 0 ? 800 : 1500); } catch (InterruptedException e) { return true; }
            String now = Shell.run("settings get global private_dns_mode").out.trim();
            String actualHost = expectedHost == null ? "" : cleanHost(Shell.run("settings get global private_dns_specifier").out);
            if (now.equals(want) && (expectedHost == null || actualHost.equalsIgnoreCase(expectedHost))) {
                if (i > 0) log.append("\n✓ Set again after it was switched back");
                return true;
            }
            log.append("\n• Private DNS is \"").append(now).append("\" instead of \"").append(want).append("\": setting it again");
            Shell.run(fix);
        }
        log.append("\n✗ Something keeps switching Private DNS back (ADNS's own settings?)");
        return false;
    }

    /** Live readout for the Ads tab: what is detected now and what the rule says. Blocking. */
    static String describeNow(Context c) {
        SharedPreferences p = Actions.prefs(c);
        if (!Shell.waitForBinder(2000) || !Shell.hasPermission()) return "✗ Shizuku not running / no permission";
        String net = currentNetwork(c);
        StringBuilder sb = new StringBuilder();
        int rule;
        if (net.equals("mobile")) { sb.append("Connection: mobile data"); rule = p.getInt(P_MOBILE, BLOCK); }
        else if (net.equals("wifi:?")) { sb.append("Connection: Wi-Fi, name not readable\n  ").append(Actions.lastWifiStatus.trim().replace('\n', ' ')); rule = -1; }
        else if (net.startsWith("wifi:")) {
            String ssid = net.substring(5);
            boolean listed = Actions.ssidListed(Actions.ssids(p, P_SSIDS), ssid);
            sb.append("Connection: Wi-Fi \"").append(ssid).append("\" — ").append(listed ? "listed" : "not listed");
            rule = p.getInt(listed ? P_LISTED : P_OTHER, listed ? ALLOW : BLOCK);
        } else { sb.append("Connection: none"); rule = -1; }
        if (rule >= 0) sb.append("\nRule: ").append(LABELS[rule]);
        String mode = Shell.run("settings get global private_dns_mode").out.trim();
        String host = Shell.run("settings get global private_dns_specifier").out.trim();
        boolean on = "hostname".equals(mode);
        boolean mine = on && cleanHost(host).equalsIgnoreCase(myDnsHost(p));
        sb.append("\nPrivate DNS now: ").append(!on ? "OFF (" + mode + ")" : (mine ? PROVIDERS[providerIndex(p)] + " (" : "Hostname (") + host + ")");
        String ruleHost = hostForProviderRule(p, rule);
        if ((rule == BLOCK && (!on || mine))
                || (ruleHost != null && (!on || !cleanHost(host).equalsIgnoreCase(ruleHost)))
                || (rule == ALLOW && on)) sb.append("\n⚠ Doesn't match the rule yet");
        sb.append("\nBackground service: ").append(WatchService.running ? "running" : "NOT running");
        if (!p.getBoolean(P_ENABLED, false)) sb.append("\n⚠ The switch above is off");
        return sb.toString();
    }

    /** Hostname currently in Private DNS (what ADNS set), or null. Blocking. */
    static String readSystemHost() {
        String mode = Shell.run("settings get global private_dns_mode").out.trim();
        String host = Shell.run("settings get global private_dns_specifier").out.trim();
        if (!"hostname".equals(mode) || host.isEmpty() || host.equals("null")) return null;
        return host;
    }

    private static String save(SharedPreferences p, StringBuilder log) {
        String s = log.toString().trim();
        p.edit().putString(P_LAST, s).apply();
        return s;
    }
}
