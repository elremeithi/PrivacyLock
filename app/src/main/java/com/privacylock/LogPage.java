package com.privacylock;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** "Network log" tab: apps → the domains each app looked up. */
final class LogPage extends LinearLayout {
    private final Activity act;
    private final PackageManager pm;
    private final int pad;
    private final TextView state, title;
    private final Button removeOwnerBtn, backBtn;
    private final android.widget.Switch onSwitch;
    private final CheckBox userApps, sysApps;
    private final EditText search;
    private final ListView list;
    private final Adapter adapter = new Adapter();
    private final Map<String, AppInfo> infoCache = new HashMap<>();
    private String openPkg; // null = app list

    private static final class AppInfo { String label; Drawable icon; boolean system; }

    LogPage(Activity act) {
        super(act);
        this.act = act;
        pm = act.getPackageManager();
        pad = (int) (16 * act.getResources().getDisplayMetrics().density);
        setOrientation(VERTICAL);
        setPadding(pad, pad / 2, pad, 0);

        onSwitch = new android.widget.Switch(act);
        onSwitch.setText("Log connections (runs in background)");
        onSwitch.setTextSize(16);
        onSwitch.setPadding(0, pad / 2, 0, pad / 2);
        onSwitch.setChecked(Actions.prefs(act).getBoolean(ConnLogger.P_ENABLED, false));
        onSwitch.setOnCheckedChangeListener((v, on) -> {
            Actions.prefs(act).edit().putBoolean(ConnLogger.P_ENABLED, on).commit();
            WatchService.sync(act);
            updateState();
        });
        addView(onSwitch);

        state = new TextView(act);
        addView(state);

        LinearLayout btns = new LinearLayout(act);
        Button refresh = new Button(act);
        refresh.setText("Refresh");
        refresh.setOnClickListener(v -> reload());
        Button clear = new Button(act);
        clear.setText("Clear log");
        clear.setOnClickListener(v -> new android.app.AlertDialog.Builder(act)
                .setMessage("Delete the whole connection log?")
                .setPositiveButton("Clear", (d, w) -> new Thread(() -> { LogDb.get(act).clear(); act.runOnUiThread(this::reload); }).start())
                .setNegativeButton("Cancel", null).show());
        btns.addView(refresh, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        btns.addView(clear, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        addView(btns);

        // Only shown if an earlier version made the app device owner: lets you undo that.
        removeOwnerBtn = new Button(act);
        removeOwnerBtn.setText("Remove device owner (from old log method)");
        removeOwnerBtn.setOnClickListener(v -> new Thread(() -> {
            String msg = NetLog.disable(act);
            act.runOnUiThread(() -> { updateState(); android.widget.Toast.makeText(act, msg, android.widget.Toast.LENGTH_LONG).show(); });
        }).start());
        addView(removeOwnerBtn);

        // NextDNS: turns IPs into the domains apps asked for
        Button ndBtn = new Button(act);
        ndBtn.setText("NextDNS settings (API key, profile)…");
        ndBtn.setOnClickListener(v -> nextDnsDialog());
        addView(ndBtn);

        LinearLayout filters = new LinearLayout(act);
        userApps = new CheckBox(act);
        userApps.setText("User apps");
        userApps.setChecked(true);
        sysApps = new CheckBox(act);
        sysApps.setText("System apps");
        sysApps.setChecked(true);
        userApps.setOnCheckedChangeListener((b, on) -> reload());
        sysApps.setOnCheckedChangeListener((b, on) -> reload());
        filters.addView(userApps);
        filters.addView(sysApps);
        addView(filters);

        search = new EditText(act);
        search.setSingleLine();
        search.setHint("Search apps");
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { reload(); }
        });
        addView(search);

        LinearLayout nav = new LinearLayout(act);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        backBtn = new Button(act);
        backBtn.setText("‹ All apps");
        backBtn.setOnClickListener(v -> { openPkg = null; search.setText(""); reload(); });
        title = new TextView(act);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(15);
        nav.addView(backBtn);
        nav.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        addView(nav);

        list = new ListView(act);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            if (openPkg == null) { openPkg = adapter.items.get(pos).key; search.setText(""); reload(); }
        });
        addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
    }

    /** Called when the tab is shown. */
    void onShow() {
        updateState();
        reload();
    }

    private void nextDnsDialog() {
        android.content.SharedPreferences p = Actions.prefs(act);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        TextView info = new TextView(act);
        info.setText("Shows the domain each app connected to by matching your NextDNS query log.\n\n"
                + "API key: my.nextdns.io → Account → API. You can change it here any time.\n"
                + "Profile and device are read from your ADNS hostname; fill them in only if that fails.");
        box.addView(info);
        EditText key = field("API key", p.getString(NextDns.P_KEY, ""));
        key.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        EditText prof = field("Profile ID (auto: " + (NextDns.profile(p).isEmpty() ? "not found" : NextDns.profile(p)) + ")", p.getString(NextDns.P_PROFILE, ""));
        EditText dev = field("Device name (auto: " + (NextDns.device(p).isEmpty() ? "none" : NextDns.device(p)) + ")", p.getString(NextDns.P_DEVICE, ""));
        CheckBox only = new CheckBox(act);
        only.setText("Only use this phone's lookups (if a device name is known)");
        only.setChecked(p.getBoolean(NextDns.P_ONLY_DEVICE, true));
        box.addView(key); box.addView(prof); box.addView(dev); box.addView(only);
        android.widget.ScrollView sv = new android.widget.ScrollView(act);
        sv.addView(box);
        new android.app.AlertDialog.Builder(act)
                .setTitle("NextDNS domain matching")
                .setView(sv)
                .setPositiveButton("Save & test", (d, w) -> {
                    p.edit().putString(NextDns.P_KEY, key.getText().toString().trim())
                            .putString(NextDns.P_PROFILE, prof.getText().toString().trim())
                            .putString(NextDns.P_DEVICE, dev.getText().toString().trim())
                            .putBoolean(NextDns.P_ONLY_DEVICE, only.isChecked()).apply();
                    new Thread(() -> {
                        String msg = NextDns.test(act);
                        act.runOnUiThread(() -> {
                            updateState();
                            new android.app.AlertDialog.Builder(act).setMessage(msg).setPositiveButton("OK", null).show();
                        });
                    }).start();
                })
                .setNeutralButton("Use built-in", (d, w) -> {
                    NextDns.resetToDefaults(act);
                    new Thread(() -> {
                        String msg = NextDns.test(act);
                        act.runOnUiThread(() -> {
                            updateState();
                            new android.app.AlertDialog.Builder(act).setMessage(msg).setPositiveButton("OK", null).show();
                        });
                    }).start();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private EditText field(String hint, String value) {
        EditText e = new EditText(act);
        e.setSingleLine();
        e.setHint(hint);
        e.setText(value);
        return e;
    }

    private void updateState() {
        android.content.SharedPreferences p = Actions.prefs(act);
        boolean on = p.getBoolean(ConnLogger.P_ENABLED, false);
        boolean nd = NextDns.configured(p);
        String ndStatus = p.getString(NextDns.P_STATUS, "");
        state.setText(on
                ? (nd ? "Shows the domains each app connected to, matched from your NextDNS log. New entries appear after about 1–3 minutes. "
                        + "Connections that can't be matched show the IP or server name. Full URLs (paths) are never visible: HTTPS encrypts them."
                        + (ndStatus.isEmpty() ? "" : "\n" + ndStatus)
                      : "Showing IPs and server names. Set up NextDNS domain matching below to see the actual domains.")
                : "Turn on to record which domains each app (user and system) connects to. Uses Shizuku, no VPN.");
        removeOwnerBtn.setVisibility(NetLog.isOwner(act) ? VISIBLE : GONE);
    }

    private AppInfo info(String pkg) {
        AppInfo i = infoCache.get(pkg);
        if (i != null) return i;
        i = new AppInfo();
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            i.label = pm.getApplicationLabel(ai).toString();
            i.icon = pm.getApplicationIcon(ai);
            i.system = (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (PackageManager.NameNotFoundException e) {
            i.label = pkg;
            i.system = !pkg.contains("."); // e.g. "android", "(unknown)", shared uid names
        }
        infoCache.put(pkg, i);
        return i;
    }

    private void reload() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        boolean showUser = userApps.isChecked(), showSys = sysApps.isChecked();
        String pkg = openPkg;
        new Thread(() -> {
            List<LogDb.Agg> out = new ArrayList<>();
            if (pkg == null) {
                for (LogDb.Agg a : LogDb.get(act).apps()) {
                    AppInfo i = info(a.key);
                    if (i.system ? !showSys : !showUser) continue;
                    if (!q.isEmpty() && !i.label.toLowerCase(Locale.ROOT).contains(q) && !a.key.contains(q)) continue;
                    out.add(a);
                }
            } else {
                for (LogDb.Agg a : LogDb.get(act).names(pkg))
                    if (q.isEmpty() || a.key.toLowerCase(Locale.ROOT).contains(q)) out.add(a);
            }
            act.runOnUiThread(() -> {
                backBtn.setVisibility(pkg == null ? GONE : VISIBLE);
                userApps.setVisibility(pkg == null ? VISIBLE : GONE);
                sysApps.setVisibility(pkg == null ? VISIBLE : GONE);
                search.setHint(pkg == null ? "Search apps" : "Search domains");
                title.setText(pkg == null ? out.size() + " apps" : info(pkg).label + " · " + out.size() + " domains/servers");
                adapter.items = out;
                adapter.notifyDataSetChanged();
            });
        }).start();
    }

    private final class Adapter extends BaseAdapter {
        List<LogDb.Agg> items = new ArrayList<>();
        public int getCount() { return items.size(); }
        public Object getItem(int p) { return items.get(p); }
        public long getItemId(int p) { return p; }

        public View getView(int pos, View convert, ViewGroup parent) {
            Context c = parent.getContext();
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, pad / 2, 0, pad / 2);
            LogDb.Agg a = items.get(pos);
            TextView t = new TextView(c);
            String when = DateUtils.getRelativeTimeSpanString(a.last).toString();
            if (openPkg == null) {
                AppInfo i = info(a.key);
                ImageView iv = new ImageView(c);
                iv.setImageDrawable(i.icon);
                int s = pad * 2;
                LayoutParams lp = new LayoutParams(s, s);
                lp.setMarginEnd(pad);
                row.addView(iv, lp);
                t.setText(i.label + (i.system ? "  (system)" : "") + "\n" + a.matched + " domains"
                        + (a.distinct > a.matched ? " + " + (a.distinct - a.matched) + " IPs" : "") + " · " + a.count + " connections · " + when);
            } else {
                String port = a.port == 443 ? "HTTPS" : a.port == 80 ? "HTTP" : a.port == 853 ? "DNS-over-TLS" : a.port == 53 ? "DNS" : "port " + a.port;
                if (a.matched == 1) {
                    t.setText(a.key + "\n" + port + " · " + a.count + "× · " + when);
                } else {
                    String owner = ConnLogger.owner(a.key);
                    t.setText(a.key + (owner != null ? "  · " + owner : "") + "\nunmatched · " + port + " · " + a.count + "× · " + when);
                    t.setAlpha(0.7f);
                }
            }
            row.addView(t, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            return row;
        }
    }
}
