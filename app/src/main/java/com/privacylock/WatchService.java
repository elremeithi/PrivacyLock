package com.privacylock;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.media.AudioManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground service: screen lock/unlock (Privacy Lock) and network changes (Ad blocking). */
public class WatchService extends Service {
    private static final String CH = "watch";
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private ConnectivityManager cm;
    private boolean netRegistered;
    private ConnLogger connLogger;

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            Context app = getApplicationContext();
            SharedPreferences p = Actions.prefs(app);
            if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) {
                startPolling();
                if (connLogger != null) connLogger.setScreenOn(true);
                return;
            }
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                stopPolling(); lastFg = null; MicPrompt.close();
                if (connLogger != null) connLogger.setScreenOn(false);
            }
            if (!p.getBoolean(Actions.P_ENABLED, false)) return;
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                // During a call the proximity sensor turns the screen off: never block the mic then.
                if (inCall()) return;
                exec.execute(() -> Actions.lockdown(app, false));
            } else if (Intent.ACTION_USER_PRESENT.equals(i.getAction()) && p.getBoolean(Actions.P_RESTORE, true)) {
                exec.execute(() -> Actions.restore(app, true));
            }
        }
    };

    // Network changes come in bursts; wait for things to settle before checking.
    // Own thread, so ad rules never wait behind other Shizuku work.
    private final ExecutorService adsExec = Executors.newSingleThreadExecutor();
    private int adsRetries;
    private final Runnable applyAds = () -> adsExec.execute(() -> {
        String r = AdRules.apply(getApplicationContext(), false);
        if (AdRules.RETRY.equals(r) && adsRetries++ < 30) main.postDelayed(this.applyAdsRef(), 700);
    });
    private Runnable applyAdsRef() { return applyAds; }
    // Safety net: re-check the network every minute in case a change was missed.
    private final Runnable adsWatchdog = new Runnable() {
        @Override public void run() {
            if (Actions.prefs(WatchService.this).getBoolean(AdRules.P_ENABLED, false))
                adsExec.execute(() -> AdRules.apply(getApplicationContext(), false));
            main.postDelayed(this, 30_000);
        }
    };

    // Watch Wi-Fi and mobile networks directly (not just the "default" network): with a VPN such as the
    // NextDNS app the default network stays the VPN, so Wi-Fi changes underneath were never seen.
    private ConnectivityManager.NetworkCallback watchCb() {
        return new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { schedule(); }
            @Override public void onLost(Network n) { schedule(); }
        };
    }
    private final ConnectivityManager.NetworkCallback wifiCb = watchCb(), cellCb = watchCb();

    // ---- Allowed apps: watch which app is in front while the screen is on ----
    private String lastFg;
    private FakeLocation fake;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            Context app = getApplicationContext();
            SharedPreferences p = Actions.prefs(app);
            boolean allowWanted = p.getBoolean(Actions.P_ENABLED, false) && AllowList.any(p);
            boolean blockWanted = BlockList.any(p);
            boolean fakeWanted = p.getBoolean(FakeLocation.P_ENABLED, false) || BlockList.locOn(p);
            if (!fakeWanted && fake != null && fake.isActive()) fake.stop("fake location turned off");
            if ((allowWanted || fakeWanted || blockWanted) && !AllowList.hasUsageAccess(app)) {
                exec.execute(() -> { if (!AllowList.grantUsageAccess(app)) Reminders.usageAccess(app); });
                main.postDelayed(this, 5000);
                return;
            }
            if (!allowWanted && !fakeWanted && !blockWanted) {
                main.postDelayed(this, 5000); // idle check, cheap
                return;
            }
            exec.execute(() -> {
                String fg = AllowList.foreground(app);
                if (fg != null && !fg.equals(lastFg)) {
                    lastFg = fg;
                    MicPrompt.advance(fg);
                    if (blockWanted) BlockList.onForeground(app, fg);
                    MicPrompt.foreground(app, fg, () -> {
                        exec.execute(() -> BlockList.onForeground(app, lastFg));
                        main.post(() -> { if (fake != null) fake.refresh(lastFg); });
                    });
                    if (allowWanted) AllowList.onForeground(app, fg);
                    if (fakeWanted) main.post(() -> fake.onForeground(fg));
                } else if (fakeWanted && fake != null && !fake.isActive() && lastFg == null) {
                    main.post(() -> fake.onForeground(null));
                }
            });
            main.postDelayed(this, 400); // quick, so an allowed app gets the mic almost at once
        }
    };

    // Coalesce a bulk change into one re-evaluation.
    private final Runnable updatePrivacyChoices = () -> {
        String fg = lastFg;
        exec.execute(() -> BlockList.onForeground(getApplicationContext(), fg));
        if (fake != null) fake.refresh(lastFg);
    };

    // GPS tab settings changed: re-apply fake/real for the current app
    private final SharedPreferences.OnSharedPreferenceChangeListener fakePrefs = (sp, key) -> {
        if (key != null && key.startsWith(MicPrompt.PREFIX)) {
            main.removeCallbacks(updatePrivacyChoices);
            main.postDelayed(updatePrivacyChoices, 150);
            return;
        }
        if (BlockList.P_ON.equals(key) || (key != null && (key.startsWith("block_") || key.startsWith(MicPrompt.PREFIX)))) {
            // switched on/off or lists changed: apply to the app in front right away
            String fg = lastFg;
            exec.execute(() -> BlockList.onForeground(getApplicationContext(), fg));
        }
        
        if (key != null && (BlockList.P_ON.equals(key) || key.startsWith("fake_") || key.startsWith(MicPrompt.PREFIX) || key.equals(BlockList.P_LOC) || key.equals(BlockList.MODE_KEYS[2])) && !key.equals(FakeLocation.P_LAST) && fake != null)
            main.post(() -> fake.refresh(lastFg));
    };

    // ---- Calls: ringing / in a call (phone or app calls) turns the mic on ----
    private android.media.AudioManager audio;
    private AudioManager.OnModeChangedListener modeListener;
    private boolean micOnForCall;

    private boolean inCall() {
        int m = audio == null ? AudioManager.MODE_NORMAL : audio.getMode();
        return m == AudioManager.MODE_RINGTONE || m == AudioManager.MODE_IN_CALL
                || m == AudioManager.MODE_IN_COMMUNICATION || m == AudioManager.MODE_CALL_SCREENING;
    }

    private void onAudioMode(int mode) {
        Context app = getApplicationContext();
        SharedPreferences p = Actions.prefs(app);
        if (!p.getBoolean(Actions.P_ENABLED, false) || !p.getBoolean(Actions.P_CALLS, true)) return;
        if (inCall()) {
            if (!micOnForCall) {
                micOnForCall = true;
                exec.execute(() -> {
                    Actions.micForCall(app);
                    // an app call (WhatsApp etc.) from a virtually blocked app stays blocked
                    if (mode == AudioManager.MODE_IN_COMMUNICATION) BlockList.onForeground(app, lastFg);
                });
            }
        } else if (mode == AudioManager.MODE_NORMAL && micOnForCall) {
            micOnForCall = false;
            android.app.KeyguardManager km = getSystemService(android.app.KeyguardManager.class);
            if (km.isKeyguardLocked()) exec.execute(() -> Actions.micAfterCall(app));
        }
    }

    private void startPolling() { main.removeCallbacks(poll); main.post(poll); }
    private void stopPolling() { main.removeCallbacks(poll); }

    private void schedule() {
        if (!Actions.prefs(this).getBoolean(AdRules.P_ENABLED, false)) return;
        main.removeCallbacks(applyAds);
        adsRetries = 0;
        main.postDelayed(applyAds, 300); // tiny settle delay only: switch right away
    }

    static boolean anyEnabled(Context c) {
        SharedPreferences p = Actions.prefs(c);
        return p.getBoolean(Actions.P_ENABLED, false) || p.getBoolean(AdRules.P_ENABLED, false)
                || p.getBoolean(ConnLogger.P_ENABLED, false) || p.getBoolean(FakeLocation.P_ENABLED, false)
                || BlockList.any(p);
    }

    /** Starts the service if a feature is on, stops it otherwise. */
    static void sync(Context c) {
        Intent i = new Intent(c, WatchService.class);
        try {
            if (anyEnabled(c)) c.startForegroundService(i); else c.stopService(i);
        } catch (RuntimeException e) {
            // e.g. background start not allowed; never crash the caller
            Actions.prefs(c).edit().putString(Actions.P_LAST, "✗ Could not start background service: " + e).apply();
        }
    }

    static volatile boolean running;

    @Override public void onCreate() {
        super.onCreate();
        running = true;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "Background watcher", NotificationManager.IMPORTANCE_MIN));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat_shield)
                .setContentTitle("Privacy Lock is active")
                .setContentText("Watching screen lock, network changes and connections")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        registerReceiver(screen, f, Context.RECEIVER_EXPORTED); // system broadcasts

        if (getSystemService(android.os.PowerManager.class).isInteractive()) startPolling();

        fake = new FakeLocation(this);
        Actions.prefs(this).registerOnSharedPreferenceChangeListener(fakePrefs);

        audio = getSystemService(AudioManager.class);
        modeListener = this::onAudioMode;
        try { audio.addOnModeChangedListener(getMainExecutor(), modeListener); } catch (RuntimeException ignored) {}

        cm = getSystemService(ConnectivityManager.class);
        try {
            cm.registerNetworkCallback(new android.net.NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCb);
            cm.registerNetworkCallback(new android.net.NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR).build(), cellCb);
            netRegistered = true;
            main.postDelayed(adsWatchdog, 60_000);
        } catch (RuntimeException e) {
            Actions.prefs(this).edit().putString(AdRules.P_LAST, "✗ Can't watch network changes: " + e).apply();
        }
    }

    /** Starts or stops the connection logger to match its switch. */
    private void syncLogger() {
        boolean want = Actions.prefs(this).getBoolean(ConnLogger.P_ENABLED, false);
        if (want && connLogger == null) {
            connLogger = new ConnLogger(this);
            connLogger.setScreenOn(getSystemService(android.os.PowerManager.class).isInteractive());
            connLogger.start();
        } else if (!want && connLogger != null) {
            connLogger.stop();
            connLogger = null;
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!anyEnabled(this)) { stopSelf(); return START_NOT_STICKY; }
        syncLogger();
        Reminders.batteryIfNeeded(this);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        unregisterReceiver(screen);
        if (netRegistered) {
            try { cm.unregisterNetworkCallback(wifiCb); } catch (RuntimeException ignored) {}
            try { cm.unregisterNetworkCallback(cellCb); } catch (RuntimeException ignored) {}
        }
        main.removeCallbacks(adsWatchdog);
        main.removeCallbacks(updatePrivacyChoices);
        main.removeCallbacks(applyAds);
        adsExec.shutdownNow();
        main.removeCallbacks(applyAds);
        stopPolling();
        Actions.prefs(this).unregisterOnSharedPreferenceChangeListener(fakePrefs);
        MicPrompt.close();
        if (fake != null) fake.stop("service stopped");
        if (audio != null && modeListener != null) try { audio.removeOnModeChangedListener(modeListener); } catch (RuntimeException ignored) {}
        if (connLogger != null) connLogger.stop();
        exec.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
