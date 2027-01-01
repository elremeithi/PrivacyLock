package com.privacylock;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.location.LocationManager;
import android.location.provider.ProviderProperties;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.text.DateFormat;
import java.util.Date;
import java.util.Random;


/**
 * Fake (mock) location. Android's mock location is the same for every app, so per-app control works by
 * switching it on/off depending on which app is in front:
 *  - "Everyone fake except listed apps": listed apps in front → real location, otherwise fake.
 *  - "Only listed apps get fake": listed apps in front → fake, otherwise real.
 * Privacy Pilot becomes the mock location app through Shizuku (same as Developer options → Select mock location app).
 */
final class FakeLocation {
    static final String P_ENABLED = "fake_enabled";
    static final String P_LAT = "fake_lat", P_LON = "fake_lon";
    static final String P_MODE = "fake_mode";
    static final String P_INTERVAL = "fake_interval_ms";
    static final String P_RADIUS_KM = "fake_radius_km";
    static final String P_WHO = "fake_who";            // 0 everyone except listed, 1 only listed
    static final String P_APPS = "fake_apps";
    static final String P_LAST = "fake_last_log";
    static final String[] MODES = {"Fixed point", "Random nearby", "Random city", "Random worldwide"};
    static final String[] WHO = {"Everyone gets fake, listed apps get real", "Only listed apps get fake, others real"};

    private static final String[] PROVIDERS = {LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER};
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    static volatile boolean delivering;
    private volatile boolean active;           // mock providers are installed and being fed
    private LocationPlan plan;
    // Main-thread snapshot for the GPS page. Never persist each rotation.
    static String current;
    static long nextChange;
    private final Random rnd = new Random();

    FakeLocation(Context c) { ctx = c.getApplicationContext(); }

    private SharedPreferences prefs() { return Actions.prefs(ctx); }

    /** Lets Privacy Pilot act as the mock location app (through Shizuku). Blocking. */
    static boolean grantMock(Context c) {
        if (!Shell.waitForBinder(3000) || !Shell.hasPermission()) return false;
        Shell.run("appops set " + c.getPackageName() + " android:mock_location allow");
        return Shell.run("appops get " + c.getPackageName() + " android:mock_location").out.contains("allow");
    }

    /** Turn off both sources that can request mock location. Keep the rule for later. */
    static void disable(Context c) {
        SharedPreferences p = Actions.prefs(c);
        SharedPreferences.Editor edit = p.edit().putBoolean(P_ENABLED, false);
        if (BlockList.active(p, 2)) {
            edit.putInt("saved_" + BlockList.MODE_KEYS[2], BlockList.savedMode(p, 2))
                    .putInt(BlockList.MODE_KEYS[2], BlockList.OFF);
        }
        edit.apply();
        WatchService.sync(c);
    }

    /** Decides fake vs real for the app now in front. Call on the main thread. */
    static boolean wantsFake(Context ctx, SharedPreferences p, String pkg) {
        if (MicPrompt.isAllowed(p, 2, pkg)) return false;
        if (BlockList.blocked(ctx, p, 2, pkg)) return true;
        if (!p.getBoolean(P_ENABLED, false)) return false;
        if (pkg != null && MicPrompt.choice(p, 2, pkg) == 2) return true;
        boolean listed = pkg != null && AllowList.get(p, P_APPS).contains(pkg);
        return p.getInt(P_WHO, 0) == 0 ? !listed : listed;
    }

    void onForeground(String pkg) {
        if (wantsFake(ctx, prefs(), pkg)) start(pkg);
        else stop(pkg == null ? "off" : "real location for " + AllowList.label(ctx, pkg));
    }

    /** Re-evaluates without a foreground change (settings changed). */
    void refresh(String pkg) {
        if (!wantsFake(ctx, prefs(), pkg)) { stop("app rule or setting"); return; }
        if (!active) { start(pkg); return; }
        configure();
        publish();
    }

    void shuffle() {
        if (!active) return;
        plan.shuffle(SystemClock.elapsedRealtime());
        publish();
    }

    private void publish() {
        main.removeCallbacks(feed);
        feed.run();
    }

    private void configure() {
        SharedPreferences p = prefs();
        plan.configure(p.getInt(P_MODE, 0),
                Double.longBitsToDouble(p.getLong(P_LAT, Double.doubleToLongBits(25.2048))),
                Double.longBitsToDouble(p.getLong(P_LON, Double.doubleToLongBits(55.2708))),
                p.getFloat(P_RADIUS_KM, 5f), p.getLong(P_INTERVAL, 0), SystemClock.elapsedRealtime());
    }

    private void start(String pkg) {
        if (active) return;
        LocationManager lm = ctx.getSystemService(LocationManager.class);
        plan = new LocationPlan(rnd);
        configure();
        int ok = 0;
        StringBuilder err = new StringBuilder();
        for (String prov : PROVIDERS) {
            try {
                try { lm.removeTestProvider(prov); } catch (Exception ignored) {}
                lm.addTestProvider(prov, new ProviderProperties.Builder()
                        .setHasAltitudeSupport(true).setHasSpeedSupport(true).setHasBearingSupport(true)
                        .setAccuracy(ProviderProperties.ACCURACY_FINE).setPowerUsage(ProviderProperties.POWER_USAGE_LOW).build());
                lm.setTestProviderEnabled(prov, true);
                ok++;
            } catch (SecurityException e) {
                err.append("not the mock location app");
                break;
            } catch (Exception e) {
                err.append(prov).append(": ").append(e.getMessage()).append("; ");
            }
        }
        if (ok == 0) {
            log("✗ Fake location couldn't start (" + err + "). Open the GPS tab and tap Grant.");
            // try to fix the permission in the background for next time
            new Thread(() -> grantMock(ctx)).start();
            return;
        }
        active = true;
        publish();
        log("Mock session started" + (pkg == null ? "" : " (in front: " + AllowList.label(ctx, pkg) + ")"));
    }

    void stop(String why) {
        setDelivering(false);
        if (!active) return;
        active = false;
        current = null;
        nextChange = 0;
        plan = null;
        main.removeCallbacks(feed);
        LocationManager lm = ctx.getSystemService(LocationManager.class);
        for (String prov : PROVIDERS) try { lm.removeTestProvider(prov); } catch (Exception ignored) {}
        log("• Real location" + (why == null || why.isEmpty() ? "" : ": " + why));
    }

    boolean isActive() { return active; }

    // Feed every provider the same point until the next scheduled change.
    private final Runnable feed = new Runnable() {
        @Override public void run() {
            if (!active) return;
            LocationManager lm = ctx.getSystemService(LocationManager.class);
            plan.advance(SystemClock.elapsedRealtime());
            boolean delivered = false;
            for (String prov : PROVIDERS) {
                try {
                    Location l = new Location(prov);
                    l.setLatitude(plan.lat);
                    l.setLongitude(plan.lon);
                    l.setAltitude(20);
                    l.setAccuracy(5f);
                    l.setSpeed(0f);
                    l.setBearing(0f);
                    l.setTime(System.currentTimeMillis());
                    l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
                    lm.setTestProviderLocation(prov, l);
                    delivered = true;
                } catch (Exception ignored) {}
            }
            setDelivering(delivered);
            current = delivered ? fmt(plan.lat, plan.lon) : "No mock provider accepted the point";
            nextChange = plan.next;
            long delay = plan.next == 0 ? 1000 : Math.min(1000, plan.next - SystemClock.elapsedRealtime());
            main.postDelayed(this, Math.max(1, delay));
        }
    };

    private void setDelivering(boolean value) {
        if (delivering == value) return;
        delivering = value;
        try {
            android.service.quicksettings.TileService.requestListeningState(ctx,
                    new android.content.ComponentName(ctx, FakeTile.class));
        } catch (RuntimeException ignored) {}
        prefs().edit().putBoolean("tile_fake_active", value).apply();
    }

    static String fmt(double la, double lo) {
        return String.format(java.util.Locale.ROOT, "%.5f, %.5f", la, lo);
    }

    private void log(String s) {
        prefs().edit().putString(P_LAST, DateFormat.getTimeInstance().format(new Date()) + "  " + s).apply();
    }
}
