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
import java.util.Set;

/**
 * Fake (mock) location. Android's mock location is the same for every app, so per-app control works by
 * switching it on/off depending on which app is in front:
 *  - "Everyone fake except listed apps": listed apps in front → real location, otherwise fake.
 *  - "Only listed apps get fake": listed apps in front → fake, otherwise real.
 * Privacy Lock becomes the mock location app through Shizuku (same as Developer options → Select mock location app).
 */
final class FakeLocation {
    static final String P_ENABLED = "fake_enabled";
    static final String P_LAT = "fake_lat", P_LON = "fake_lon";
    static final String P_MODE = "fake_mode";          // 0 fixed, 1 random near point, 2 random city
    static final String P_RADIUS_KM = "fake_radius_km";
    static final String P_WHO = "fake_who";            // 0 everyone except listed, 1 only listed
    static final String P_APPS = "fake_apps";
    static final String P_LAST = "fake_last_log";
    static final String[] MODES = {"Fixed point (chosen on the map)", "Random near the point", "Random city in the world"};
    static final String[] WHO = {"Everyone gets fake, listed apps get real", "Only listed apps get fake, others real"};

    private static final String[] PROVIDERS = {LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER};
    private static final double[][] CITIES = {
            {25.2048, 55.2708}, {24.4539, 54.3773}, {51.5072, -0.1276}, {48.8566, 2.3522}, {52.5200, 13.4050}, {41.9028, 12.4964},
            {40.4168, -3.7038}, {59.3293, 18.0686}, {55.7558, 37.6173}, {41.0082, 28.9784}, {30.0444, 31.2357}, {-1.2921, 36.8219},
            {6.5244, 3.3792}, {-33.9249, 18.4241}, {19.0760, 72.8777}, {28.6139, 77.2090}, {13.7563, 100.5018}, {1.3521, 103.8198},
            {35.6762, 139.6503}, {37.5665, 126.9780}, {31.2304, 121.4737}, {22.3193, 114.1694}, {-33.8688, 151.2093}, {-37.8136, 144.9631},
            {-36.8485, 174.7633}, {40.7128, -74.0060}, {34.0522, -118.2437}, {41.8781, -87.6298}, {43.6532, -79.3832}, {49.2827, -123.1207},
            {19.4326, -99.1332}, {-23.5505, -46.6333}, {-34.6037, -58.3816}, {-12.0464, -77.0428}, {4.7110, -74.0721}, {64.1466, -21.9426},
            {60.1699, 24.9384}, {50.0755, 14.4378}, {47.4979, 19.0402}, {38.7223, -9.1393}};

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    static volatile boolean delivering;
    private boolean active;           // mock providers are installed and being fed
    private double lat, lon;
    private final Random rnd = new Random();

    FakeLocation(Context c) { ctx = c.getApplicationContext(); }

    private SharedPreferences prefs() { return Actions.prefs(ctx); }

    /** Lets Privacy Lock act as the mock location app (through Shizuku). Blocking. */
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
    void refresh(String pkg) { if (active) stop(""); onForeground(pkg); }

    private void start(String pkg) {
        if (active) return;
        LocationManager lm = ctx.getSystemService(LocationManager.class);
        pickPoint();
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
        main.post(feed);
        log("✓ Fake location on: " + fmt(lat, lon) + (pkg == null ? "" : " (in front: " + AllowList.label(ctx, pkg) + ")"));
    }

    void stop(String why) {
        setDelivering(false);
        if (!active) return;
        active = false;
        main.removeCallbacks(feed);
        LocationManager lm = ctx.getSystemService(LocationManager.class);
        for (String prov : PROVIDERS) try { lm.removeTestProvider(prov); } catch (Exception ignored) {}
        log("• Real location" + (why == null || why.isEmpty() ? "" : ": " + why));
    }

    boolean isActive() { return active; }

    /** Chooses the point for this session according to the mode. */
    private void pickPoint() {
        SharedPreferences p = prefs();
        double bLat = Double.longBitsToDouble(p.getLong(P_LAT, Double.doubleToLongBits(25.2048)));
        double bLon = Double.longBitsToDouble(p.getLong(P_LON, Double.doubleToLongBits(55.2708)));
        switch (p.getInt(P_MODE, 0)) {
            case 1: {
                double r = p.getFloat(P_RADIUS_KM, 5f) * Math.sqrt(rnd.nextDouble());
                double a = rnd.nextDouble() * 2 * Math.PI;
                lat = bLat + (r / 111.32) * Math.cos(a);
                lon = bLon + (r / (111.32 * Math.cos(Math.toRadians(bLat)))) * Math.sin(a);
                break;
            }
            case 2: {
                double[] c = CITIES[rnd.nextInt(CITIES.length)];
                lat = c[0] + (rnd.nextDouble() - 0.5) * 0.04;
                lon = c[1] + (rnd.nextDouble() - 0.5) * 0.04;
                break;
            }
            default: lat = bLat; lon = bLon;
        }
    }

    /** Feeds the fake position every second, with tiny jitter so it looks like a real fix. */
    private final Runnable feed = new Runnable() {
        @Override public void run() {
            if (!active) return;
            LocationManager lm = ctx.getSystemService(LocationManager.class);
            boolean delivered = false;
            for (String prov : PROVIDERS) {
                try {
                    Location l = new Location(prov);
                    l.setLatitude(lat + (rnd.nextDouble() - 0.5) * 0.00002);
                    l.setLongitude(lon + (rnd.nextDouble() - 0.5) * 0.00002);
                    l.setAltitude(20 + rnd.nextDouble() * 5);
                    l.setAccuracy(3f + rnd.nextFloat() * 4f);
                    l.setSpeed(0f);
                    l.setBearing(0f);
                    l.setTime(System.currentTimeMillis());
                    l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
                    lm.setTestProviderLocation(prov, l);
                    delivered = true;
                } catch (Exception ignored) {}
            }
            setDelivering(delivered);
            main.postDelayed(this, 1000);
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
