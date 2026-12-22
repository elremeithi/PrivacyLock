package com.privacylock;

import android.content.pm.PackageManager;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuRemoteProcess;

/** Runs shell commands as the shell (ADB) user through Shizuku. */
final class Shell {
    private Shell() {}

    /** Waits (up to timeoutMs) for the Shizuku binder; needed when the process was just started by a broadcast. */
    static boolean waitForBinder(long timeoutMs) {
        if (Shizuku.pingBinder()) return true;
        CountDownLatch latch = new CountDownLatch(1);
        Shizuku.OnBinderReceivedListener l = latch::countDown;
        Shizuku.addBinderReceivedListenerSticky(l);
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        } finally {
            Shizuku.removeBinderReceivedListener(l);
        }
        return Shizuku.pingBinder();
    }

    static boolean hasPermission() {
        return Shizuku.pingBinder() && !Shizuku.isPreV11()
                && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
    }

    static final class Result {
        final int exit; final String out;
        Result(int exit, String out) { this.exit = exit; this.out = out; }
        boolean ok() { return exit == 0 && !out.toLowerCase().contains("exception") && !out.toLowerCase().contains("unknown command"); }
    }

    static Result run(String cmd) {
        try {
            Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
            m.setAccessible(true);
            ShizukuRemoteProcess p = (ShizukuRemoteProcess) m.invoke(null, new String[]{"sh", "-c", cmd + " 2>&1"}, null, null);
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
            }
            int exit = p.waitFor();
            return new Result(exit, sb.toString().trim());
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            return new Result(-1, c.toString());
        }
    }
}
