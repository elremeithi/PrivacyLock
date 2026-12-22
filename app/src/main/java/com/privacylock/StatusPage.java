package com.privacylock;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import rikka.shizuku.Shizuku;

/** "Status" tab: what the app depends on, what's running, and what's missing. */
final class StatusPage extends ScrollView {
    static final String SHIZUKU_PKG = "moe.shizuku.privileged.api";
    static final String ADNS_PKG = "com.eyalm.adns";

    enum Level { OK, MISSING, OPTIONAL, INFO }

    static final class Check {
        final Level level; final String title, detail, action; final Runnable fix;
        Check(Level l, String t, String d, String a, Runnable f) { level = l; title = t; detail = d; action = a; fix = f; }
    }

    private final Activity act;
    private final SharedPreferences prefs;
    private final LinearLayout list;
    private final TextView summary;
    private final int pad;
    private Consumer<String> onSummary;
    private volatile boolean checking;
    private volatile boolean networkBlocked;
    private static boolean remindedThisLaunch;

    StatusPage(Activity act) {
        super(act);
        this.act = act;
        prefs = Actions.prefs(act);
        pad = (int) (16 * act.getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad / 2, pad, pad);
        addView(root);

        summary = new TextView(act);
        summary.setTextSize(17);
        summary.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(summary);

        Button again = new Button(act);
        again.setText("Check again");
        again.setOnClickListener(v -> refresh());
        root.addView(again);

        list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list);

        // NextDNS API key, editable right here
        TextView h = new TextView(act);
        h.setText("NextDNS API key");
        h.setTypeface(Typeface.DEFAULT_BOLD);
        h.setTextSize(15);
        h.setPadding(0, pad, 0, 4);
        root.addView(h);
        TextView hint = new TextView(act);
        hint.setText("From my.nextdns.io → Account → API. Used by the Log tab to show domains.");
        root.addView(hint);
        NextDns.ensureDefaults(act);
        android.widget.EditText key = new android.widget.EditText(act);
        key.setSingleLine();
        key.setHint("Paste your API key");
        key.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        key.setText(prefs.getString(NextDns.P_KEY, ""));
        root.addView(key);
        LinearLayout kb = new LinearLayout(act);
        Button save = new Button(act);
        save.setText("Save & test");
        save.setOnClickListener(v -> {
            prefs.edit().putString(NextDns.P_KEY, key.getText().toString().trim()).apply();
            new Thread(() -> {
                String msg = NextDns.test(act);
                act.runOnUiThread(() -> {
                    android.widget.Toast.makeText(act, msg, android.widget.Toast.LENGTH_LONG).show();
                    refresh();
                });
            }).start();
        });
        Button builtin = new Button(act);
        builtin.setText("Use built-in");
        builtin.setOnClickListener(v -> {
            NextDns.resetToDefaults(act);
            key.setText(prefs.getString(NextDns.P_KEY, ""));
            refresh();
        });
        kb.addView(save, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        kb.addView(builtin, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        root.addView(kb);
    }

    /** Called with a one-line summary after each check, for the header on other tabs. */
    void setOnSummary(Consumer<String> c) { onSummary = c; }

    void refresh() {
        if (checking) return;
        checking = true;
        summary.setText("Checking…");
        new Thread(() -> {
            List<Check> checks;
            networkBlocked = false;
            try { checks = collect(); } catch (Throwable t) {
                checks = new ArrayList<>();
                checks.add(new Check(Level.MISSING, "Check failed", t.toString(), null, null));
            }
            List<Check> fin = checks;
            act.runOnUiThread(() -> {
                render(fin);
                checking = false;
                if (!remindedThisLaunch) { remindedThisLaunch = true; remindMissing(fin); }
            });
        }).start();
    }

    // ---------------- the checks ----------------
    private List<Check> collect() {
        List<Check> out = new ArrayList<>();
        PackageManager pm = act.getPackageManager();
        boolean lockOn = prefs.getBoolean(Actions.P_ENABLED, false);
        boolean adsOn = prefs.getBoolean(AdRules.P_ENABLED, false);
        boolean logOn = prefs.getBoolean(ConnLogger.P_ENABLED, false);

        // --- Shizuku (needed by everything) ---
        boolean shizukuInstalled = installed(pm, SHIZUKU_PKG);
        boolean running = Shell.waitForBinder(1500);
        boolean perm = running && Shell.hasPermission();
        if (!shizukuInstalled && !running) {
            out.add(new Check(Level.MISSING, "Shizuku app", "Not installed. Needed for everything: Lock, Ads and Log. Get it from GitHub (RikkaApps/Shizuku) or the Play Store.",
                    "Open download page", () -> open("https://github.com/RikkaApps/Shizuku/releases")));
        } else {
            out.add(new Check(Level.OK, "Shizuku app", "Installed", null, null));
        }
        if (shizukuInstalled || running) {
            out.add(running
                    ? new Check(Level.OK, "Shizuku service", "Running" + (Shizuku.pingBinder() ? ", version " + safeVersion() : ""), null, null)
                    : new Check(Level.MISSING, "Shizuku service", "Not running. Open Shizuku and start it (Wireless debugging). After a reboot it has to be started again unless you use its auto-start.",
                    "Open Shizuku", () -> launch(SHIZUKU_PKG)));
            if (running) out.add(perm
                    ? new Check(Level.OK, "Shizuku permission", "Granted to Privacy Lock", null, null)
                    : new Check(Level.MISSING, "Shizuku permission", "Privacy Lock isn't allowed to use Shizuku yet.",
                    "Grant", () -> { Shizuku.requestPermission(1); }));
        }

        // --- Android permissions / background ---
        // GrapheneOS "Network" permission: off for apps that gained INTERNET in an update.
        // The permission can look granted while access is blocked, so test it for real.
        Boolean netOk = NetCheck.test(act);
        if (netOk == null) out.add(new Check(Level.INFO, "Network permission", "Can't test: the phone has no internet connection right now", null, null));
        else if (netOk) out.add(new Check(Level.OK, "Network permission", "Allowed", null, null));
        else {
            out.add(new Check(Level.MISSING, "Network permission", "Blocked. The phone is online but Privacy Lock can't reach the internet, so NextDNS domains and server names don't work. "
                    + "Settings → Apps → Privacy Lock → Permissions → Network → Allow.",
                    "Open settings", () -> NetCheck.openAppSettings(act)));
            networkBlocked = true;
        }

        boolean notif = act.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        out.add(notif ? new Check(Level.OK, "Notifications", "Allowed", null, null)
                : new Check(Level.OPTIONAL, "Notifications", "Off. The background service still runs, but its notification is hidden and Android is more likely to stop it.",
                "Allow", () -> act.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 2)));
        boolean battery = act.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(act.getPackageName());
        out.add(battery ? new Check(Level.OK, "Battery: unrestricted", "Android won't put Privacy Lock to sleep", null, null)
                : new Check(lockOn || adsOn || logOn ? Level.MISSING : Level.OPTIONAL, "Battery: unrestricted",
                "Optimized. Android may stop the background service, so locks and network changes get missed.",
                "Allow", () -> { try { act.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + act.getPackageName()))); } catch (Exception ignored) {} }));

        boolean anyOn = lockOn || adsOn || logOn;
        boolean svc = serviceRunning();
        if (anyOn) out.add(svc ? new Check(Level.OK, "Background service", "Running", null, null)
                : new Check(Level.MISSING, "Background service", "Not running although a feature is on.", "Start", () -> WatchService.sync(act)));
        else out.add(new Check(Level.INFO, "Background service", "Off: no feature is turned on yet", null, null));

        // --- Lock tab ---
        out.add(new Check(lockOn ? Level.OK : Level.OPTIONAL, "Lock: turn off on lock", lockOn ? "On" : "Off: turn it on in the Lock tab", null, null));
        if (lockOn) {
            int homes = Actions.homeSsids(prefs).size();
            out.add(new Check(homes > 0 ? Level.OK : Level.OPTIONAL, "Lock: home Wi-Fi", homes > 0 ? homes + " network(s) set"
                    : "None set: it acts on every lock, anywhere", null, null));
            if (perm) {
                String ssid = Actions.currentSsid();
                out.add(new Check(Level.INFO, "Wi-Fi now", ssid == null ? "Not connected to Wi-Fi"
                        : "\"" + ssid + "\"" + (Actions.homeSsids(prefs).contains(ssid) ? " (home)" : ""), null, null));
            }
            int m = MicCam.method(prefs);
            int nMic = MicCam.blockedCount(prefs, MicCam.MIC), nCam = MicCam.blockedCount(prefs, MicCam.CAM);
            out.add(new Check(Level.INFO, "Lock: mic & camera method", MicCam.METHODS[m]
                    + (nMic + nCam > 0 ? " · now blocked per app: mic " + nMic + ", camera " + nCam : ""), null, null));
            if (m == 0) {
                boolean instant = perm && Shell.run("settings get secure lockscreen.power_button_instantly_locks").out.trim().equals("1");
                if (instant) out.add(new Check(Level.OPTIONAL, "Lock: power button instantly locks",
                        "On. With system toggles, Android refuses to block mic/camera after the phone is locked. Turn it off and use a short lock delay, or pick the per-app method.", null, null));
            }
            boolean allowSet = AllowList.any(prefs);
            if (allowSet) {
                boolean usage = AllowList.hasUsageAccess(act);
                out.add(usage ? new Check(Level.OK, "Allowed apps: usage access", "Granted: can see which app is open", null, null)
                        : new Check(Level.MISSING, "Allowed apps: usage access", "Needed to see which app is open.",
                        "Grant", () -> new Thread(() -> { AllowList.grantUsageAccess(act); act.runOnUiThread(this::refresh); }).start()));
            }
        }

        // --- Ads tab ---
        boolean adns = installed(pm, ADNS_PKG);
        out.add(adns ? new Check(Level.OK, "ADNS app", "Installed", null, null)
                : new Check(adsOn ? Level.MISSING : Level.OPTIONAL, "ADNS app", "Not installed. Needed for the Ads tab (it sets up your ad-blocking DNS).", null, null));
        out.add(new Check(adsOn ? Level.OK : Level.OPTIONAL, "Ads: switch by network", adsOn ? "On" : "Off: turn it on in the Ads tab", null, null));
        String sysHost = null, mode = null;
        if (perm) {
            mode = Shell.run("settings get global private_dns_mode").out.trim();
            sysHost = AdRules.readSystemHost();
        }
        String host = prefs.getString(AdRules.P_HOST, "").trim();
        if (adsOn) {
            out.add(!host.isEmpty() || sysHost != null
                    ? new Check(Level.OK, "Ads: ADNS hostname", !host.isEmpty() ? host : sysHost + " (from Private DNS)", null, null)
                    : new Check(Level.MISSING, "Ads: ADNS hostname", "Unknown. Turn ADNS on, then tap \"Copy from ADNS\" in the Ads tab.", null, null));
        }
        if (mode != null) {
            String m = "hostname".equals(mode) ? "On, " + sysHost + " (ads blocked)" : "opportunistic".equals(mode) ? "Automatic (ads not blocked)"
                    : "off".equals(mode) ? "Off (ads not blocked)" : "Automatic (ads not blocked)";
            out.add(new Check(Level.INFO, "Private DNS now", m, null, null));
        }

        // --- Log tab ---
        out.add(new Check(logOn ? Level.OK : Level.OPTIONAL, "Log: connections", logOn ? "On" : "Off: turn it on in the Log tab", null, null));
        // --- NextDNS (Log tab domains) ---
        NextDns.ensureDefaults(act);
        String nextApp = findPackage(pm, "nextdns");
        out.add(nextApp != null
                ? new Check(Level.OK, "NextDNS app", "Installed (" + nextApp + "). Not required: ADNS already uses your NextDNS profile.", null, null)
                : new Check(Level.INFO, "NextDNS app", "Not installed. Not required: ADNS connects to NextDNS for you.", null, null));
        String key = prefs.getString(NextDns.P_KEY, "").trim();
        out.add(key.isEmpty()
                ? new Check(logOn ? Level.MISSING : Level.OPTIONAL, "NextDNS API key", "Not set. Without it the log shows IPs instead of domains. Set it in Log → NextDNS settings.", null, null)
                : new Check(Level.OK, "NextDNS API key", (NextDns.isDefaultKey(prefs) ? "Built-in key" : "Your own key") + " ending …" + key.substring(Math.max(0, key.length() - 4)), null, null));
        String profile = NextDns.profile(prefs), dev = NextDns.device(prefs);
        out.add(profile.isEmpty()
                ? new Check(logOn ? Level.MISSING : Level.OPTIONAL, "NextDNS profile", "Unknown. Turn ADNS on, or enter the profile ID in Log → NextDNS settings.", null, null)
                : new Check(Level.OK, "NextDNS profile", profile + (dev.isEmpty() ? "" : ", device \"" + dev + "\""), null, null));
        if (!key.isEmpty() && !profile.isEmpty()) {
            String t = NextDns.test(act);
            boolean ok = t.startsWith("✓");
            out.add(ok ? new Check(Level.OK, "NextDNS API", "Key accepted, log readable", null, null)
                    : new Check(logOn ? Level.MISSING : Level.OPTIONAL, "NextDNS API", t.replaceFirst("^✗ ", ""), null, null));
            if (ok && mode != null && !"hostname".equals(mode))
                out.add(new Check(Level.OPTIONAL, "NextDNS in use now", "Private DNS isn't using NextDNS right now, so new connections show as IPs until ADNS is on again.", null, null));
        }
        if (logOn) {
            String st = prefs.getString(NextDns.P_STATUS, "");
            if (!st.isEmpty()) out.add(new Check(st.startsWith("✓") ? Level.INFO : Level.MISSING, "Last NextDNS sync", st.replaceFirst("^[✓✗] ", ""), null, null));
        }
        if (NetLog.isOwner(act))
            out.add(new Check(Level.OPTIONAL, "Device owner (old log method)", "Still set from version 3.1. Not needed any more, and it blocks uninstalling.",
                    "Remove", () -> new Thread(() -> { NetLog.disable(act); act.runOnUiThread(this::refresh); }).start()));
        return out;
    }

    /** On opening the app: one popup listing everything missing. */
    private void remindMissing(List<Check> checks) {
        StringBuilder sb = new StringBuilder();
        for (Check c : checks) if (c.level == Level.MISSING) sb.append("• ").append(c.title).append("\n");
        if (sb.length() == 0 || act.isFinishing()) return;
        new android.app.AlertDialog.Builder(act)
                .setTitle("Needed for the full experience")
                .setMessage(sb.toString().trim() + "\n\nEach one has a fix button on the Status tab.")
                .setPositiveButton("Show me", (d, w) -> { if (onShowStatus != null) onShowStatus.run(); })
                .setNegativeButton("Later", null)
                .show();
    }

    private Runnable onShowStatus;
    void setOnShowStatus(Runnable r) { onShowStatus = r; }

    // ---------------- rendering ----------------
    private void render(List<Check> checks) {
        list.removeAllViews();
        int missing = 0, optional = 0;
        for (Check c : checks) {
            if (c.level == Level.MISSING) missing++;
            if (c.level == Level.OPTIONAL) optional++;
            list.addView(row(c));
        }
        String s = missing == 0 ? "✓ Everything needed is ready" + (optional > 0 ? " · " + optional + " optional" : "")
                : "✗ " + missing + (missing == 1 ? " thing needs" : " things need") + " attention";
        summary.setText(s);
        if (onSummary != null) onSummary.accept(s);
    }

    private LinearLayout row(Check c) {
        LinearLayout row = new LinearLayout(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, pad / 2, 0, pad / 2);
        TextView icon = new TextView(act);
        icon.setTextSize(18);
        icon.setText(c.level == Level.OK ? "✓" : c.level == Level.MISSING ? "✗" : c.level == Level.OPTIONAL ? "○" : "ℹ");
        icon.setTextColor(c.level == Level.OK ? 0xFF2E9E4F : c.level == Level.MISSING ? 0xFFD93025 : 0xFF8A8A8A);
        icon.setMinWidth(pad * 2);
        row.addView(icon);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(act);
        t.setText(c.title);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        TextView d = new TextView(act);
        d.setText(c.detail);
        col.addView(t);
        col.addView(d);
        row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        if (c.action != null && c.fix != null) {
            Button b = new Button(act);
            b.setText(c.action);
            b.setOnClickListener(v -> { c.fix.run(); postDelayed(this::refresh, 1500); });
            row.addView(b);
        }
        return row;
    }

    // ---------------- helpers ----------------
    private static boolean installed(PackageManager pm, String pkg) {
        try { pm.getPackageInfo(pkg, 0); return true; } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    /** First installed package whose name contains the text, or null. */
    private static String findPackage(PackageManager pm, String part) {
        for (android.content.pm.ApplicationInfo ai : pm.getInstalledApplications(0))
            if (ai.packageName.toLowerCase().contains(part)) return ai.packageName;
        return null;
    }

    private static String safeVersion() {
        try { return String.valueOf(Shizuku.getVersion()); } catch (Throwable t) { return "?"; }
    }

    @SuppressWarnings("deprecation")
    private boolean serviceRunning() {
        ActivityManager am = act.getSystemService(ActivityManager.class);
        for (ActivityManager.RunningServiceInfo s : am.getRunningServices(50))
            if (s.service.getClassName().equals(WatchService.class.getName())) return true;
        return false;
    }

    private void launch(String pkg) {
        Intent i = act.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) act.startActivity(i);
    }

    private void open(String url) {
        try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) {}
    }
}
