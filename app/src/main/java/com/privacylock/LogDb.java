package com.privacylock;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;

/**
 * Network log storage.
 *  events   – each new connection an app made (app, IP, time), waiting to be matched to a domain
 *  dnsmap   – IP → domain, from NextDNS's log (resolved on the phone), with the query time
 *  app_names– the result shown in the Log tab: per app, each domain (or IP when unmatched)
 *  names    – reverse-DNS cache for IPs that couldn't be matched
 */
final class LogDb extends SQLiteOpenHelper {
    private static final long KEEP_MS = 30L * 24 * 3600 * 1000;
    private static LogDb inst;

    static synchronized LogDb get(Context c) {
        if (inst == null) inst = new LogDb(c.getApplicationContext());
        return inst;
    }

    private LogDb(Context c) { super(c, "netlog.db", null, 3); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE events (pkg TEXT NOT NULL, ip TEXT NOT NULL, port INTEGER NOT NULL, ts INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX events_ts ON events(ts)");
        db.execSQL("CREATE TABLE dnsmap (ip TEXT NOT NULL, domain TEXT NOT NULL, ts INTEGER NOT NULL, PRIMARY KEY (ip, domain, ts))");
        db.execSQL("CREATE TABLE app_names (pkg TEXT NOT NULL, name TEXT NOT NULL, matched INTEGER NOT NULL, port INTEGER NOT NULL,"
                + " count INTEGER NOT NULL, first INTEGER NOT NULL, last INTEGER NOT NULL, PRIMARY KEY (pkg, name))");
        db.execSQL("CREATE INDEX app_names_last ON app_names(last)");
        db.execSQL("CREATE TABLE IF NOT EXISTS names (ip TEXT PRIMARY KEY, name TEXT NOT NULL, ts INTEGER NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) {
        db.execSQL("DROP TABLE IF EXISTS dns");
        db.execSQL("DROP TABLE IF EXISTS conn");
        onCreate(db);
    }

    // ---- writes ----
    void addEvent(String pkg, String ip, int port, long ts) {
        getWritableDatabase().execSQL("INSERT INTO events VALUES (?,?,?,?)", new Object[]{pkg, ip, port, ts});
    }

    void addDns(String ip, String domain, long ts) {
        getWritableDatabase().execSQL("INSERT OR IGNORE INTO dnsmap VALUES (?,?,?)", new Object[]{ip, domain, ts});
    }

    /**
     * Matches waiting connections to domains. A connection gets the domain whose lookup returned its IP
     * most recently before it (up to 30 min before, or 15 s after to allow for clock skew).
     * Connections still unmatched after waitMs are shown by IP / server name instead.
     */
    int match(long waitMs) {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        int done = 0;
        db.beginTransaction();
        try {
            List<Object[]> evs = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT rowid, pkg, ip, port, ts FROM events ORDER BY ts LIMIT 2000", null)) {
                while (c.moveToNext()) evs.add(new Object[]{c.getLong(0), c.getString(1), c.getString(2), c.getInt(3), c.getLong(4)});
            }
            for (Object[] e : evs) {
                long id = (long) e[0], ts = (long) e[4];
                String pkg = (String) e[1], ip = (String) e[2];
                int port = (int) e[3];
                String domain = null;
                try (Cursor c = db.rawQuery("SELECT domain FROM dnsmap WHERE ip = ? AND ts BETWEEN ? AND ? ORDER BY ts DESC LIMIT 1",
                        new String[]{ip, String.valueOf(ts - 30 * 60_000), String.valueOf(ts + 15_000)})) {
                    if (c.moveToNext()) domain = c.getString(0);
                }
                if (domain == null && now - ts < waitMs) continue; // NextDNS log may still be catching up
                String name = domain;
                if (name == null) {
                    String rev = name(ip);
                    name = rev == null || rev.isEmpty() ? ip : rev + " (" + ip + ")";
                }
                db.execSQL("INSERT INTO app_names VALUES (?,?,?,?,1,?,?) ON CONFLICT(pkg, name) DO UPDATE SET count = count + 1,"
                                + " last = MAX(last, excluded.last), port = excluded.port",
                        new Object[]{pkg, name, domain != null ? 1 : 0, port, ts, ts});
                db.execSQL("DELETE FROM events WHERE rowid = ?", new Object[]{id});
                done++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return done;
    }

    void prune() {
        long cut = System.currentTimeMillis() - KEEP_MS;
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("DELETE FROM app_names WHERE last < ?", new Object[]{cut});
        db.execSQL("DELETE FROM dnsmap WHERE ts < ?", new Object[]{System.currentTimeMillis() - 24 * 3600_000L});
        db.execSQL("DELETE FROM events WHERE ts < ?", new Object[]{System.currentTimeMillis() - 24 * 3600_000L});
    }

    void clear() {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("DELETE FROM app_names");
        db.execSQL("DELETE FROM events");
    }

    // ---- reverse-DNS cache ----
    String name(String ip) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT name FROM names WHERE ip = ?", new String[]{ip})) {
            return c.moveToNext() ? c.getString(0) : null;
        }
    }

    void putName(String ip, String name) {
        getWritableDatabase().execSQL("INSERT OR REPLACE INTO names VALUES (?,?,?)", new Object[]{ip, name, System.currentTimeMillis()});
    }

    /** IPs of waiting connections with no reverse name looked up yet. */
    List<String> unnamed(int limit) {
        List<String> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT DISTINCT ip FROM events WHERE ip NOT IN (SELECT ip FROM names) LIMIT " + limit, null)) {
            while (c.moveToNext()) out.add(c.getString(0));
        }
        return out;
    }

    int dnsCount() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(DISTINCT domain) FROM dnsmap", null)) {
            return c.moveToNext() ? c.getInt(0) : 0;
        }
    }

    // ---- queries for the UI ----
    static final class Agg { String key; int port; int count; long last; int distinct; int matched; }

    /** Per app: connections, distinct names, last seen, how many names are real domains. */
    List<Agg> apps() {
        List<Agg> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT pkg, SUM(count), MAX(last), COUNT(*), SUM(matched) FROM app_names GROUP BY pkg ORDER BY MAX(last) DESC", null)) {
            while (c.moveToNext()) {
                Agg a = new Agg();
                a.key = c.getString(0); a.count = c.getInt(1); a.last = c.getLong(2); a.distinct = c.getInt(3); a.matched = c.getInt(4);
                out.add(a);
            }
        }
        return out;
    }

    /** Domains (and unmatched IPs) for one app, domains first. */
    List<Agg> names(String pkg) {
        List<Agg> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT name, port, count, last, matched FROM app_names WHERE pkg = ? ORDER BY matched DESC, last DESC", new String[]{pkg})) {
            while (c.moveToNext()) {
                Agg a = new Agg();
                a.key = c.getString(0); a.port = c.getInt(1); a.count = c.getInt(2); a.last = c.getLong(3); a.matched = c.getInt(4);
                out.add(a);
            }
        }
        return out;
    }
}
