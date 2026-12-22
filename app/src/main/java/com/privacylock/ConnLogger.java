package com.privacylock;

import android.content.Context;
import android.content.pm.PackageManager;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuRemoteProcess;

/**
 * Logs which servers each app connects to by reading the kernel's connection tables
 * (/proc/net/tcp, tcp6, udp, udp6) through Shizuku. One long-running shell loop, not a process per read.
 */
final class ConnLogger {
    static final String P_ENABLED = "netlog_enabled";
    private static final String MARK = "--END--";

    private final Context ctx;
    private final PackageManager pm;
    private volatile boolean running;
    private volatile int intervalSec = 3;
    private Thread reader, namer;
    private ShizukuRemoteProcess proc;
    private Set<String> previous = new HashSet<>();
    private final Map<Integer, String> uidNames = new HashMap<>();

    ConnLogger(Context c) {
        ctx = c.getApplicationContext();
        pm = ctx.getPackageManager();
    }

    synchronized void start() {
        if (running) return;
        running = true;
        reader = new Thread(this::readLoop, "conn-reader");
        reader.start();
        namer = new Thread(this::nameLoop, "conn-namer");
        namer.start();
    }

    synchronized void stop() {
        running = false;
        killProc();
        if (reader != null) reader.interrupt();
        if (namer != null) namer.interrupt();
    }

    /** Read more often while the screen is on. Restarts the shell loop with the new interval. */
    void setScreenOn(boolean on) {
        int want = on ? 3 : 15;
        if (want != intervalSec) { intervalSec = want; killProc(); }
    }

    private synchronized void killProc() {
        if (proc != null) { try { proc.destroy(); } catch (Throwable ignored) {} proc = null; }
    }

    private void readLoop() {
        while (running) {
            try {
                if (!Shell.waitForBinder(10_000) || !Shell.hasPermission()) { Reminders.shizuku(ctx); Thread.sleep(30_000); continue; }
                String cmd = "while true; do for f in tcp tcp6 udp udp6; do echo \"#$f\"; cat /proc/net/$f; done; echo " + MARK
                        + "; sleep " + intervalSec + "; done";
                Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
                m.setAccessible(true);
                ShizukuRemoteProcess p = (ShizukuRemoteProcess) m.invoke(null, new String[]{"sh", "-c", cmd}, null, null);
                synchronized (this) { proc = p; }
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String proto = "tcp", line;
                    Set<String> snapshot = new HashSet<>();
                    while (running && (line = r.readLine()) != null) {
                        if (line.equals(MARK)) { commit(snapshot); snapshot = new HashSet<>(); }
                        else if (line.startsWith("#")) proto = line.substring(1).replace("6", "");
                        else parse(line, proto, snapshot);
                    }
                }
                killProc();
            } catch (InterruptedException e) {
                return;
            } catch (Throwable t) {
                try { Thread.sleep(10_000); } catch (InterruptedException e) { return; }
            }
        }
    }

    /** One /proc/net line → "uid|ip|port|proto|localport" if it is an outgoing connection. */
    private static void parse(String line, String proto, Set<String> out) {
        String[] f = line.trim().split("\\s+");
        if (f.length < 8 || !f[0].endsWith(":")) return;
        String st = f[3];
        // tcp: 01 ESTABLISHED, 02 SYN_SENT; udp: 01 = connected socket
        if (!st.equals("01") && !st.equals("02")) return;
        String[] rem = f[2].split(":"), loc = f[1].split(":");
        String ip = hexToIp(rem[0]);
        if (ip == null) return;
        int port = Integer.parseInt(rem[1], 16);
        int lport = Integer.parseInt(loc[1], 16);
        out.add(f[7] + "|" + ip + "|" + port + "|" + proto + "|" + lport);
    }

    private void commit(Set<String> snapshot) {
        long now = System.currentTimeMillis();
        LogDb db = LogDb.get(ctx);
        for (String k : snapshot) {
            if (previous.contains(k)) continue; // still the same connection
            String[] p = k.split("\\|");
            db.addEvent(pkgFor(Integer.parseInt(p[0])), p[1], Integer.parseInt(p[2]), now);
        }
        previous = snapshot;
    }

    private String pkgFor(int uid) {
        String n = uidNames.get(uid);
        if (n != null) return n;
        switch (uid) { // well-known system ids without a package
            case 0: n = "root (system)"; break;
            case 1000: n = "android"; break;
            case 1013: n = "Media server (system)"; break;
            case 1020: n = "mDNS (system)"; break;
            case 1051: n = "DNS resolver (system)"; break;
            case 1052: n = "DNS-over-TLS (system)"; break;
            case 1073: n = "Network stack (system)"; break;
        }
        if (n != null) { uidNames.put(uid, n); return n; }
        String[] pk = pm.getPackagesForUid(uid);
        if (pk != null && pk.length == 1) n = pk[0];
        else {
            String name = pm.getNameForUid(uid); // e.g. "android.uid.system:1000"
            n = name != null ? name : (uid == 0 ? "root" : "uid " + uid);
        }
        uidNames.put(uid, n);
        return n;
    }

    /** Kernel hex address → printable IP; null for unspecified or loopback. */
    static String hexToIp(String hex) {
        try {
            byte[] b;
            if (hex.length() == 8) {
                b = new byte[4];
                for (int i = 0; i < 4; i++) b[3 - i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            } else if (hex.length() == 32) {
                b = new byte[16];
                // four 32-bit words, each in little-endian order
                for (int w = 0; w < 4; w++)
                    for (int i = 0; i < 4; i++)
                        b[w * 4 + 3 - i] = (byte) Integer.parseInt(hex.substring(w * 8 + i * 2, w * 8 + i * 2 + 2), 16);
                boolean mapped = true;
                for (int i = 0; i < 10; i++) if (b[i] != 0) mapped = false;
                if (mapped && b[10] == (byte) 0xff && b[11] == (byte) 0xff) b = new byte[]{b[12], b[13], b[14], b[15]};
            } else return null;
            InetAddress a = InetAddress.getByAddress(b);
            if (a.isAnyLocalAddress() || a.isLoopbackAddress()) return null;
            return a.getHostAddress();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Background: every 30 s fetch the NextDNS log and match connections to domains;
     * reverse-DNS names for IPs as a fallback.
     */
    private void nameLoop() {
        LogDb db = LogDb.get(ctx);
        NextDns.ensureDefaults(ctx);
        long lastPrune = 0;
        while (running) {
            try {
                boolean nd = NextDns.configured(Actions.prefs(ctx));
                if (nd) NextDns.sync(ctx);
                for (String ip : db.unnamed(20)) {
                    String name = "";
                    try {
                        String h = InetAddress.getByName(ip).getCanonicalHostName();
                        if (!h.equals(ip)) name = h;
                    } catch (Exception ignored) {}
                    db.putName(ip, name);
                }
                // With NextDNS, wait up to 3 min for its log before falling back to the IP.
                db.match(nd ? 180_000 : 20_000);
                if (System.currentTimeMillis() - lastPrune > 3600_000) { db.prune(); lastPrune = System.currentTimeMillis(); }
                Thread.sleep(30_000);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {}
        }
    }

    /** Short owner hint for common hosting names. */
    static String owner(String name) {
        String n = name.toLowerCase();
        String[][] map = {
                {"1e100.net", "Google"}, {"googleusercontent.com", "Google Cloud"}, {"google", "Google"},
                {"amazonaws.com", "Amazon AWS"}, {"cloudfront.net", "Amazon CloudFront"}, {"akamai", "Akamai"},
                {"fbcdn.net", "Meta"}, {"facebook.com", "Meta"}, {"whatsapp", "Meta"}, {"cloudflare", "Cloudflare"},
                {"msedge.net", "Microsoft"}, {"microsoft", "Microsoft"}, {"azure", "Microsoft Azure"},
                {"fastly", "Fastly"}, {"edgecastcdn", "Edgio"}, {"hetzner", "Hetzner"}, {"your-server.de", "Hetzner"},
                {"ovh", "OVH"}, {"digitalocean", "DigitalOcean"}, {"linode", "Akamai Linode"}, {"apple.com", "Apple"},
                {"nextdns", "NextDNS"}, {"grapheneos", "GrapheneOS"}};
        for (String[] e : map) if (n.contains(e[0])) return e[1];
        return null;
    }
}
