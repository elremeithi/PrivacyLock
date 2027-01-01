package com.privacylock;

import android.app.Activity;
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
        Ui.surface(summary, R.color.highlight, 20);
        summary.setTextColor(act.getColor(R.color.accent));
        summary.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(summary);

        Button again = new Button(act);
        again.setText("Check again");
        again.setOnClickListener(v -> refresh());
        root.addView(again);

        list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list);

    }

    /** Called with a one-line summary after each check, for the header on other tabs. */
    void setOnSummary(Consumer<String> c) { onSummary = c; }

    void refresh() {
        if (checking) return;
        checking = true;
        summary.setText("Checking…");
        new Thread(() -> {
            List<Check> checks;
            try { checks = collect(); } catch (Throwable t) {
                checks = new ArrayList<>();
                checks.add(new Check(Level.MISSING, "Check failed", t.toString(), null, null));
            }
            List<Check> fin = checks;
            act.runOnUiThread(() -> {
                if (act.isDestroyed() || act.isFinishing()) return;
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

        // --- Shizuku (needed by everything) ---
        boolean shizukuInstalled = installed(pm, SHIZUKU_PKG);
        boolean running = Shell.waitForBinder(1500);
        boolean perm = running && Shell.hasPermission();
        if (!shizukuInstalled && !running) {
            out.add(new Check(Level.MISSING, "Shizuku app", "Not installed. Install Shizuku to let Privacy Pilot manage your sensors.",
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
                    ? new Check(Level.OK, "Shizuku permission", "Granted to Privacy Pilot", null, null)
                    : new Check(Level.MISSING, "Shizuku permission", "Privacy Pilot isn't allowed to use Shizuku yet.",
                    "Grant", () -> { Shizuku.requestPermission(1); }));
        }

        // --- Android permissions / background ---
        boolean anyOn = WatchService.anyEnabled(act);
        boolean notif = android.os.Build.VERSION.SDK_INT < 33 || act.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        out.add(notif ? new Check(Level.OK, "Notifications", "Allowed", null, null)
                : new Check(Level.OPTIONAL, "Notifications", "Off. The background service still runs, but its notification is hidden and Android is more likely to stop it.",
                "Allow", () -> act.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 2)));
        boolean battery = act.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(act.getPackageName());
        out.add(battery ? new Check(Level.OK, "Battery: unrestricted", "Android won't put Privacy Pilot to sleep", null, null)
                : new Check(anyOn ? Level.MISSING : Level.OPTIONAL, "Battery: unrestricted",
                "Optimized. Android may stop the background service, so sensor rules may stop working.",
                "Allow", () -> { try { act.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + act.getPackageName()))); } catch (Exception ignored) {} }));

        boolean svc = WatchService.running;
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

        boolean gps = prefs.getBoolean(FakeLocation.P_ENABLED, false);
        out.add(new Check(Level.INFO, "Fake location", gps ? "Enabled" : "Off", null, null));
        int active = 0;
        for (int i = 0; i < BlockList.KEYS.length; i++)
            if (BlockList.active(prefs, i)) active++;
        out.add(new Check(Level.INFO, "Virtual blocking",
                active == 0 ? "No active sensor rules" : active + " of 3 sensors active", null, null));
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
        checks.sort(java.util.Comparator.comparingInt(c -> c.level == Level.MISSING ? 0 :
                c.level == Level.OPTIONAL ? 1 : 2));
        for (Check c : checks) {
            if (c.level == Level.MISSING) missing++;
            if (c.level == Level.OPTIONAL) optional++;
            Ui.card(list, row(c));
        }
        String s = missing == 0 ? "Setup complete" + (optional > 0 ? " · " + optional + " optional" : "")
                : "" + missing + (missing == 1 ? " check needs" : " checks need") + " attention";
        summary.setTextColor(act.getColor(missing == 0 ? R.color.accent : R.color.warning));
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
        icon.setTextColor(c.level == Level.OK ? act.getColor(R.color.accent) : c.level == Level.MISSING ? act.getColor(R.color.warning) : 0xFF8A8A8A);
        icon.setMinWidth(pad * 2);
        row.addView(icon);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(act);
        t.setTextSize(16);
        t.setText(c.title);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        TextView d = new TextView(act);
        d.setPadding(0, pad / 4, 0, 0);
        d.setText(c.detail);
        col.addView(t);
        col.addView(d);
        row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        if (c.action != null && c.fix != null) {
            Button b = new Button(act);
            b.setText(c.action);
            b.setOnClickListener(v -> { c.fix.run(); postDelayed(this::refresh, 1500); });
            col.addView(b);
        }
        return row;
    }

    // ---------------- helpers ----------------
    private static boolean installed(PackageManager pm, String pkg) {
        try { pm.getPackageInfo(pkg, 0); return true; } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    private static String safeVersion() {
        try { return String.valueOf(Shizuku.getVersion()); } catch (Throwable t) { return "?"; }
    }

    private void launch(String pkg) {
        Intent i = act.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) act.startActivity(i);
    }

    private void open(String url) {
        try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) {}
    }
}
