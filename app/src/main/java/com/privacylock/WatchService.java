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
import android.media.AudioManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground service: screen lock/unlock (Privacy Pilot) and foreground sensor rules. */
public class WatchService extends Service {
    private static final String CH = "watch";
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            Context app = getApplicationContext();
            SharedPreferences p = Actions.prefs(app);
            if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) {
                startPolling();
                return;
            }
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                stopPolling(); lastFg = null; MicPrompt.close();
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


    // ---- Allowed apps: watch which app is in front while the screen is on ----
    private volatile String lastFg;
    private FakeLocation fake;
    private boolean destroyed;
    private final Runnable refreshFake = () -> {
        if (!destroyed && fake != null) fake.refresh(lastFg);
    };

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
                        main.post(refreshFake);
                    });
                    if (allowWanted) AllowList.onForeground(app, fg);
                    if (fakeWanted) main.post(() -> { if (!destroyed) fake.onForeground(fg); });
                } else if (fakeWanted && fake != null && !fake.isActive() && lastFg == null) {
                    main.post(() -> { if (!destroyed && lastFg == null) fake.onForeground(null); });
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
        if (key != null && !FakeLocation.P_LAST.equals(key)
                && (BlockList.P_ON.equals(key) || key.startsWith("fake_")
                || key.equals(BlockList.P_LOC) || key.equals(BlockList.MODE_KEYS[2]))) {
            main.removeCallbacks(refreshFake);
            main.post(refreshFake);
        }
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

    static boolean anyEnabled(Context c) {
        SharedPreferences p = Actions.prefs(c);
        return p.getBoolean(Actions.P_ENABLED, false)
                || p.getBoolean(FakeLocation.P_ENABLED, false)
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
                .setContentTitle("Privacy Pilot is active")
                .setContentText("Monitoring lock and sensor rules")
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

    }

    static final String SHUFFLE = "com.privacylock.SHUFFLE";

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!anyEnabled(this)) { stopSelf(); return START_NOT_STICKY; }
        if (intent != null && SHUFFLE.equals(intent.getAction())) fake.shuffle();
        Reminders.batteryIfNeeded(this);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        destroyed = true;
        main.removeCallbacks(refreshFake);
        running = false;
        unregisterReceiver(screen);
        main.removeCallbacks(updatePrivacyChoices);
        stopPolling();
        Actions.prefs(this).unregisterOnSharedPreferenceChangeListener(fakePrefs);
        MicPrompt.close();
        if (fake != null) fake.stop("service stopped");
        if (audio != null && modeListener != null) try { audio.removeOnModeChangedListener(modeListener); } catch (RuntimeException ignored) {}
        exec.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
