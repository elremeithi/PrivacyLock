package com.privacylock;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    private TextView adsNow;
    private final Runnable adsNowTick = new Runnable() {
        @Override public void run() {
            if (adsPage != null && adsPage.getVisibility() == View.VISIBLE) new Thread(() -> {
                String t = AdRules.describeNow(getApplicationContext());
                runOnUiThread(() -> { if (adsNow != null) adsNow.setText(t); });
            }).start();
            adsNow.postDelayed(this, 2000);
        }
    };
    private TextView status, lockLast, adsLast;
    private SharedPreferences prefs;
    private ScrollView lockPage, adsPage;
    private Button tabStatus, tabLock, tabAds, tabLog, tabGps, tabApps;
    private AppsPage appsPage;
    private ScrollView gpsPage;
    private StatusPage statusPage;
    private LogPage logPage;
    private int pad;

    private final Shizuku.OnRequestPermissionResultListener permListener = (code, res) -> runOnUiThread(() -> { refresh(); statusPage.refresh(); });
    private final Shizuku.OnBinderReceivedListener binderListener = () -> runOnUiThread(() -> { refresh(); statusPage.refresh(); });
    private final SharedPreferences.OnSharedPreferenceChangeListener logListener = (sp, key) -> {
        if (Actions.P_LAST.equals(key) || AdRules.P_LAST.equals(key) || FakeLocation.P_LAST.equals(key)) runOnUiThread(this::refresh);
        if (key != null && key.startsWith("block_mode_")) WatchService.sync(this);
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = Actions.prefs(this);
        NextDns.ensureDefaults(this);
        pad = dp(16);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets bars = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(outer);

        // Shared header: one-line summary of the Status checks (tap to open them)
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(pad, pad / 2, pad, 0);
        status = new TextView(this);
        status.setTextSize(15);
        status.setOnClickListener(v -> showTab(0));
        top.addView(status);
        outer.addView(top);

        // Tabs
        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(dp(8), dp(4), dp(8), dp(4));
        tabStatus = new Button(this);
        tabStatus.setText("Status");
        tabs.addView(tabStatus, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        tabLock = new Button(this);
        tabLock.setText("Lock");
        tabAds = new Button(this);
        tabAds.setText("Ads");
        tabs.addView(tabLock, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        tabs.addView(tabAds, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        tabLog = new Button(this);
        tabLog.setText("Log");
        tabs.addView(tabLog, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        tabGps = new Button(this);
        tabGps.setText("GPS");
        tabs.addView(tabGps, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        tabApps = new Button(this);
        tabApps.setText("Apps");
        tabs.addView(tabApps, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        for (Button tb : new Button[]{tabStatus, tabLock, tabAds, tabLog, tabGps, tabApps}) {
            tb.setAllCaps(false);
            tb.setPadding(0, tb.getPaddingTop(), 0, tb.getPaddingBottom());
            tb.setMinWidth(0);
            tb.setMinimumWidth(0);
        }

        statusPage = new StatusPage(this);
        statusPage.setOnShowStatus(() -> showTab(0));
        statusPage.setOnSummary(sum -> status.setText(sum + (prefs.getInt("tab2", 0) == 0 ? "" : "  ›")));
        outer.addView(statusPage, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        lockPage = page(buildLockPage());
        adsPage = page(buildAdsPage());
        outer.addView(lockPage, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        outer.addView(adsPage, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        logPage = new LogPage(this);
        outer.addView(logPage, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        gpsPage = page(buildGpsPage());
        outer.addView(gpsPage, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        appsPage = new AppsPage(this);
        outer.addView(appsPage, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        // Tab bar at the bottom
        View line = new View(this);
        line.setBackgroundColor(0x33888888);
        outer.addView(line, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1)));
        outer.addView(tabs);
        tabGps.setOnClickListener(v -> showTab(4));
        tabApps.setOnClickListener(v -> showTab(5));
        tabStatus.setOnClickListener(v -> showTab(0));
        tabLock.setOnClickListener(v -> showTab(1));
        tabAds.setOnClickListener(v -> showTab(2));
        tabLog.setOnClickListener(v -> showTab(3));
        showTab(prefs.getInt("tab2", 0));

        Shizuku.addBinderReceivedListenerSticky(binderListener);
        Shizuku.addRequestPermissionResultListener(permListener);
        prefs.registerOnSharedPreferenceChangeListener(logListener);
    }

    private void showTab(int tab) {
        prefs.edit().putInt("tab2", tab).apply();
        statusPage.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        lockPage.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
        adsPage.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);
        logPage.setVisibility(tab == 3 ? View.VISIBLE : View.GONE);
        gpsPage.setVisibility(tab == 4 ? View.VISIBLE : View.GONE);
        appsPage.setVisibility(tab == 5 ? View.VISIBLE : View.GONE);
        if (tab == 5) appsPage.load();
        Button[] nav = {tabStatus, tabLock, tabAds, tabLog, tabGps, tabApps};
        for (int i = 0; i < nav.length; i++) {
            Button item = nav[i];
            item.setSelected(i == tab);
            item.setTypeface(i == tab ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            item.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    i == tab ? 0xff00695c : 0x22888888));
            item.setTextColor(i == tab ? 0xffffffff : status.getCurrentTextColor());
        }
        if (tab == 3) logPage.onShow();
        statusPage.refresh();
    }

    private ScrollView page(LinearLayout content) {
        content.setPadding(pad, dp(8), pad, pad);
        ScrollView sv = new ScrollView(this);
        sv.addView(content);
        return sv;
    }

    // ---------- Privacy lock tab ----------
    private LinearLayout buildLockPage() {
        LinearLayout root = column();
        root.addView(featureSwitch("Enabled (runs in background, starts at boot)", Actions.P_ENABLED));

        root.addView(header("Home Wi-Fi networks (SSID)"));
        root.addView(text("Only acts when you lock the phone while connected to one of these. Checked through Shizuku, so it still works with location off. Leave empty to act on every lock, anywhere."));
        root.addView(new SsidList(this, prefs, Actions.P_SSID));

        root.addView(header("What to turn off"));
        root.addView(check("Location", Actions.P_LOC));
        root.addView(methodPicker());
        root.addView(check("Camera access", Actions.P_CAM));
        root.addView(check("Microphone access", Actions.P_MIC));
        root.addView(check("Turn them back on when I unlock (only what was turned off on lock)", Actions.P_RESTORE));
        root.addView(check("Turn the microphone on when a call rings (also on the lock screen), and never turn it off during a call", Actions.P_CALLS));

        root.addView(header("Allowed apps"));
        root.addView(text("When one of these apps is opened, its toggle is turned back on (e.g. your phone app turns the microphone on, also for an incoming call). It stays on until the next lock at home."));
        for (int i = 0; i < AllowList.KEYS.length; i++) root.addView(allowButton(i));

        root.addView(header("Virtual blocking"));
        Switch vb = new Switch(this);
        vb.setText("Master switch");
        vb.setTextSize(16);
        vb.setPadding(0, dp(8), 0, dp(8));
        vb.setChecked(BlockList.enabled(prefs));
        vb.setOnCheckedChangeListener((v, on) -> {
            if (on != BlockList.enabled(prefs)) BlockList.setEnabled(getApplicationContext(), on);
        });
        SharedPreferences.OnSharedPreferenceChangeListener vbl = (sp, k) -> {
            if (BlockList.P_ON.equals(k)) runOnUiThread(() -> { boolean o = sp.getBoolean(k, false); if (vb.isChecked() != o) vb.setChecked(o); });
        };
        switchListeners.add(vbl);
        prefs.registerOnSharedPreferenceChangeListener(vbl);
        root.addView(vb);
        root.addView(text("Pause all rules here. Turning one sensor back on while paused leaves the others off. Add Mic block, Camera block and Location block from Quick Settings → Edit."));
        for (int i = 0; i < BlockList.KEYS.length; i++) root.addView(sensorCard(i));
        Button popupPermission = new Button(this);
        popupPermission.setAllCaps(false);
        popupPermission.setText("Enable privacy choice popups");
        popupPermission.setOnClickListener(v -> startActivity(new android.content.Intent(
                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + getPackageName()))));
        root.addView(popupPermission);
        Button clearChoices = new Button(this);
        clearChoices.setAllCaps(false);
        clearChoices.setText("Clear remembered privacy choices");
        clearChoices.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setMessage("Clear all remembered privacy choices?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear", (dialog, which) -> {
                    SharedPreferences.Editor editor = prefs.edit();
                    for (String key : prefs.getAll().keySet()) if (key.startsWith("privacy_choice_") || key.startsWith("mic_choice_")) editor.remove(key);
                    editor.apply();
                }).show());
        root.addView(clearChoices);

        root.addView(text("Allow display over other apps to show privacy choices. Blocking remains active while a choice is pending."));

        root.addView(text("Rules apply to the foreground app. Phone calls keep mic access. Choose Cancel if Android asks to unblock a sensor. For location, grant mock access and choose a point under GPS."));
        root.addView(button("Restore mic and camera access now", () -> BlockList.releaseAll(getApplicationContext())));

        root.addView(header("Test"));
        root.addView(button("Turn off now (skips Wi-Fi check)", () -> Actions.lockdown(getApplicationContext(), true)));
        root.addView(button("Turn all back on now", () -> Actions.restore(getApplicationContext(), false)));

        root.addView(header("Last run"));
        lockLast = mono();
        root.addView(lockLast);
        return root;
    }

    // ---------- Ad blocking tab ----------
    private LinearLayout buildAdsPage() {
        LinearLayout root = column();
        root.addView(text("Set Android Private DNS automatically when your connection changes. Select NextDNS or a provider directly in each network rule. A manual change stays until the network changes."));
        root.addView(featureSwitch("Enabled (runs in background, starts at boot)", AdRules.P_ENABLED));
        root.addView(header("Right now"));
        adsNow = mono();
        adsNow.setText("…");
        root.addView(adsNow);

        root.addView(header("Rules"));
        root.addView(ruleRow("On mobile data", AdRules.P_MOBILE, AdRules.BLOCK));
        root.addView(ruleRow("On a listed Wi-Fi", AdRules.P_LISTED, AdRules.ALLOW));
        root.addView(ruleRow("On any other Wi-Fi", AdRules.P_OTHER, AdRules.BLOCK));

        root.addView(header("Listed Wi-Fi networks"));
        root.addView(text("For example home or work. Detected through Shizuku, so location can stay off."));
        root.addView(new SsidList(this, prefs, AdRules.P_SSIDS));

        root.addView(header("ADNS hostname"));
        root.addView(text("The Private DNS hostname ADNS uses. Turn ADNS on, then tap Copy. Leave empty to reuse whatever hostname is currently saved in Private DNS."));
        EditText host = new EditText(this);
        host.setSingleLine();
        host.setHint("e.g. abc123.dns.nextdns.io");
        host.setText(prefs.getString(AdRules.P_HOST, ""));
        host.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { prefs.edit().putString(AdRules.P_HOST, s.toString().trim()).apply(); }
        });
        root.addView(host);
        Button copy = new Button(this);
        copy.setText("Copy from ADNS (current Private DNS)");
        copy.setOnClickListener(v -> new Thread(() -> {
            String h = Shell.waitForBinder(3000) && Shell.hasPermission() ? AdRules.readSystemHost() : null;
            runOnUiThread(() -> {
                if (h == null) Toast.makeText(this, "Turn ADNS on first (Private DNS must be set to a hostname)", Toast.LENGTH_LONG).show();
                else host.setText(h);
            });
        }).start());
        root.addView(copy);

        root.addView(header("DNS provider"));
        root.addView(text("These providers also appear in the network rule menus. This selector controls the Selected DNS provider rule and manual switch below. Cloudflare DNS does not block ads. OpenDNS is not listed because a compatible Private DNS hostname could not be verified."));
        Spinner provider = spinnerFor(AdRules.PROVIDERS, AdRules.P_PROVIDER, 0);
        root.addView(provider);
        root.addView(text("Selecting a provider saves your choice. Tap Selected DNS below to activate it now, or choose Selected DNS provider in a network rule."));

        root.addView(header("Custom DNS"));
        root.addView(text("Your own DNS server, used when Custom DNS is selected. A DoH address like https://dns.alremeithi.cloud/dns-query is fine: only the hostname is used. Android's Private DNS talks DNS-over-TLS (port 853) to it, so the server must accept DoT on that hostname."));
        EditText host2 = new EditText(this);
        host2.setSingleLine();
        host2.setHint(AdRules.DEFAULT_HOST2);
        host2.setText(prefs.getString(AdRules.P_HOST2, AdRules.DEFAULT_HOST2));
        host2.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { prefs.edit().putString(AdRules.P_HOST2, AdRules.cleanHost(s.toString())).apply(); }
        });
        root.addView(host2);

        root.addView(header("Switch now"));
        root.addView(text("Sticks until the network changes, then the rules take over again."));
        LinearLayout sw = new LinearLayout(this);
        String[] names = {"NextDNS", "Selected DNS", "Off"};
        int[] rules = {AdRules.BLOCK, AdRules.MYDNS, AdRules.ALLOW};
        for (int i = 0; i < 3; i++) {
            Button b = new Button(this);
            b.setText(names[i]);
            b.setAllCaps(false);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setPadding(0, b.getPaddingTop(), 0, b.getPaddingBottom());
            final int r = rules[i];
            b.setOnClickListener(v -> new Thread(() -> {
                String out = AdRules.switchNow(getApplicationContext(), r);
                runOnUiThread(() -> Toast.makeText(this, out.substring(out.indexOf('\n') + 1), Toast.LENGTH_SHORT).show());
            }).start());
            sw.addView(b, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        }
        root.addView(sw);

        root.addView(header("When not blocking, set Private DNS to"));
        RadioGroup rg = new RadioGroup(this);
        RadioButton auto = new RadioButton(this);
        auto.setText("Automatic");
        RadioButton off = new RadioButton(this);
        off.setText("Off");
        rg.addView(auto);
        rg.addView(off);
        (prefs.getString(AdRules.P_OFF_MODE, "opportunistic").equals("off") ? off : auto).setChecked(true);
        rg.setOnCheckedChangeListener((g, id) -> prefs.edit().putString(AdRules.P_OFF_MODE, id == off.getId() ? "off" : "opportunistic").apply());
        root.addView(rg);

        root.addView(header("Test"));
        root.addView(button("Apply rules now", () -> AdRules.apply(getApplicationContext(), true)));

        root.addView(header("Last run"));
        adsLast = mono();
        root.addView(adsLast);
        return root;
    }

    private Button allowButton(int idx) {
        String key = AllowList.KEYS[idx];
        Button b = new Button(this);
        Runnable label = () -> {
            int n = AllowList.get(prefs, key).size();
            b.setText(AllowList.NAMES[idx] + ": " + (n == 0 ? "no apps" : n + (n == 1 ? " app" : " apps")));
        };
        label.run();
        b.setOnClickListener(v -> pickApps(idx, label));
        return b;
    }

    private LinearLayout sensorCard(int i) {
        LinearLayout card = column();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        card.setLayoutParams(lp);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(0x16888888);
        bg.setStroke(dp(1), 0x33888888);
        card.setBackground(bg);
        card.setPadding(dp(14), dp(6), dp(14), dp(10));
        Switch toggle = new Switch(this);
        toggle.setText(BlockList.NAMES[i]);
        toggle.setTypeface(Typeface.DEFAULT_BOLD);
        toggle.setTextSize(16);
        toggle.setMinHeight(dp(48));
        card.addView(toggle);
        Button rule = new Button(this);
        rule.setAllCaps(false);
        String[] choices = {"Only listed apps", "All apps except listed"};
        rule.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle(BlockList.NAMES[i])
                .setSingleChoiceItems(choices, BlockList.savedMode(prefs, i) - 1, (dialog, pos) -> {
                    String key = BlockList.MODE_KEYS[i];
                    SharedPreferences.Editor e = prefs.edit().putInt("saved_" + key, pos + 1);
                    if (BlockList.mode(prefs, i) != BlockList.OFF) e.putInt(key, pos + 1);
                    e.apply();
                    dialog.dismiss();
                }).show());
        card.addView(rule);
        card.addView(blockButton(i));
        Runnable refresh = () -> {
            toggle.setChecked(BlockList.active(prefs, i));
            rule.setText("Rule · " + choices[BlockList.savedMode(prefs, i) - 1]);
        };
        refresh.run();
        toggle.setOnCheckedChangeListener((v, on) -> {
            if (on != BlockList.active(prefs, i)) BlockList.setSensor(this, i, on);
        });
        SharedPreferences.OnSharedPreferenceChangeListener listener = (p, key) -> {
            if (BlockList.ruleChanged(key) || ("saved_" + BlockList.MODE_KEYS[i]).equals(key)) refresh.run();
        };
        switchListeners.add(listener);
        prefs.registerOnSharedPreferenceChangeListener(listener);
        return card;
    }

    private Button blockButton(int idx) {
        String key = BlockList.KEYS[idx];
        if (!prefs.contains(BlockList.MODE_KEYS[idx])) prefs.edit().putInt(BlockList.MODE_KEYS[idx], BlockList.mode(prefs, idx)).apply();
        Button b = new Button(this);
        Runnable label = () -> {
            int n = AllowList.get(prefs, key).size();
            b.setAllCaps(false);
            b.setText("Edit list · " + (n == 0 ? "none" : n + (n == 1 ? " app" : " apps")));
        };
        label.run();
        b.setOnClickListener(v -> pickAppsFor(BlockList.NAMES[idx] + ": listed apps", key, () -> {
            label.run();
            WatchService.sync(this);
            if (idx == 2) new Thread(() -> FakeLocation.grantMock(getApplicationContext())).start();
        }));
        return b;
    }

    /** Multi-select dialog of launchable apps (user and system). */
    private void pickApps(int idx, Runnable onDone) {
        pickAppsFor(AllowList.NAMES[idx] + ": allowed apps", AllowList.KEYS[idx], onDone);
    }

    /** Multi-select dialog of launchable apps (user and system), saved under key. */
    private void pickAppsFor(String title, String key, Runnable onDone) {
        PackageManager pm = getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        java.util.TreeMap<String, String> byLabel = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(launcher, 0)) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(getPackageName())) continue;
            byLabel.put(ri.loadLabel(pm) + "\u0000" + pkg, pkg);
        }
        java.util.Set<String> chosen = AllowList.get(prefs, key);
        // keep apps that were chosen but aren't launchable any more, so they can be removed
        for (String pkg : chosen) if (!byLabel.containsValue(pkg)) byLabel.put(pkg + "\u0000" + pkg, pkg);
        String[] pkgs = byLabel.values().toArray(new String[0]);
        String[] labels = new String[pkgs.length];
        boolean[] checked = new boolean[pkgs.length];
        int i = 0;
        for (String k : byLabel.keySet()) {
            labels[i] = k.substring(0, k.indexOf('\u0000'));
            checked[i] = chosen.contains(pkgs[i]);
            i++;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMultiChoiceItems(labels, checked, (d, which, on) -> checked[which] = on)
                .setPositiveButton("Save", (d, w) -> {
                    java.util.Set<String> out = new java.util.HashSet<>();
                    for (int j = 0; j < pkgs.length; j++) if (checked[j]) out.add(pkgs[j]);
                    AllowList.set(prefs, key, out);
                    onDone.run();
                    if (!out.isEmpty()) new Thread(() -> {
                        boolean ok = AllowList.grantUsageAccess(getApplicationContext());
                        if (!ok) runOnUiThread(() -> new android.app.AlertDialog.Builder(this)
                                .setMessage("Couldn't get usage access through Shizuku (needed to see which app is open). Make sure Shizuku is running, or allow it under Settings → Apps → Special app access → Usage access.")
                                .setPositiveButton("OK", null).show());
                    }).start();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---------- GPS (fake location) tab ----------
    private org.osmdroid.views.MapView map;
    private org.osmdroid.views.overlay.Marker pin;
    private TextView gpsPoint, gpsLast;

    private LinearLayout buildGpsPage() {
        LinearLayout root = column();
        root.addView(text("Gives apps a fake location instead of your real one. Android's fake location is the same for all apps, so Privacy Lock switches it on or off for whichever app is in front, following your list below. Location itself must be on."));
        root.addView(featureSwitch("Fake location (runs in background)", FakeLocation.P_ENABLED));
        Button grant = new Button(this);
        grant.setText("Grant mock location (via Shizuku)");
        grant.setOnClickListener(v -> new Thread(() -> {
            boolean ok = FakeLocation.grantMock(getApplicationContext()) && AllowList.grantUsageAccess(getApplicationContext());
            runOnUiThread(() -> Toast.makeText(this, ok ? "✓ Privacy Lock is now the mock location app" : "✗ Couldn't grant: is Shizuku running?", Toast.LENGTH_LONG).show());
        }).start());
        root.addView(grant);

        root.addView(header("Fake point"));
        root.addView(text("Tap the map to move the point. Drag and pinch to move around."));
        org.osmdroid.config.IConfigurationProvider cfg = org.osmdroid.config.Configuration.getInstance();
        cfg.setUserAgentValue(getPackageName());
        cfg.setOsmdroidBasePath(new java.io.File(getCacheDir(), "osmdroid"));
        cfg.setOsmdroidTileCache(new java.io.File(getCacheDir(), "osmdroid/tiles"));
        map = new org.osmdroid.views.MapView(this);
        map.setTileSource(org.osmdroid.tileprovider.tilesource.TileSourceFactory.MAPNIK);
        map.setMultiTouchControls(true);
        map.getZoomController().setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.SHOW_AND_FADEOUT);
        double lat = Double.longBitsToDouble(prefs.getLong(FakeLocation.P_LAT, Double.doubleToLongBits(25.2048)));
        double lon = Double.longBitsToDouble(prefs.getLong(FakeLocation.P_LON, Double.doubleToLongBits(55.2708)));
        org.osmdroid.util.GeoPoint gp = new org.osmdroid.util.GeoPoint(lat, lon);
        map.getController().setZoom(11.0);
        map.getController().setCenter(gp);
        pin = new org.osmdroid.views.overlay.Marker(map);
        pin.setPosition(gp);
        pin.setAnchor(org.osmdroid.views.overlay.Marker.ANCHOR_CENTER, org.osmdroid.views.overlay.Marker.ANCHOR_BOTTOM);
        pin.setTitle("Fake location");
        map.getOverlays().add(pin);
        map.getOverlays().add(new org.osmdroid.views.overlay.MapEventsOverlay(new org.osmdroid.events.MapEventsReceiver() {
            @Override public boolean singleTapConfirmedHelper(org.osmdroid.util.GeoPoint g) { setFakePoint(g.getLatitude(), g.getLongitude()); return true; }
            @Override public boolean longPressHelper(org.osmdroid.util.GeoPoint g) { setFakePoint(g.getLatitude(), g.getLongitude()); return true; }
        }));
        // let the map pan inside the scrolling page
        map.setOnTouchListener((v, ev) -> { v.getParent().requestDisallowInterceptTouchEvent(true); return false; });
        root.addView(map, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(320)));
        gpsPoint = mono();
        gpsPoint.setText("Point: " + FakeLocation.fmt(lat, lon));
        root.addView(gpsPoint);

        LinearLayout coords = new LinearLayout(this);
        EditText typed = new EditText(this);
        typed.setSingleLine();
        typed.setHint("or type: 25.2048, 55.2708");
        Button go = new Button(this);
        go.setText("Set");
        go.setOnClickListener(v -> {
            String[] parts = typed.getText().toString().split("[,\\s]+");
            try {
                double la = Double.parseDouble(parts[0]), lo = Double.parseDouble(parts[1]);
                if (Math.abs(la) > 90 || Math.abs(lo) > 180) throw new NumberFormatException();
                setFakePoint(la, lo);
                map.getController().animateTo(new org.osmdroid.util.GeoPoint(la, lo));
            } catch (Exception e) {
                Toast.makeText(this, "Type latitude, longitude, e.g. 25.2048, 55.2708", Toast.LENGTH_SHORT).show();
            }
        });
        coords.addView(typed, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        coords.addView(go);
        root.addView(coords);

        root.addView(header("Mode"));
        root.addView(spinnerFor(FakeLocation.MODES, FakeLocation.P_MODE, 0));
        LinearLayout rad = new LinearLayout(this);
        rad.setGravity(android.view.Gravity.CENTER_VERTICAL);
        rad.addView(text("Random radius (km): "));
        EditText km = new EditText(this);
        km.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        km.setText(String.valueOf(prefs.getFloat(FakeLocation.P_RADIUS_KM, 5f)));
        km.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence x, int a, int b, int c) {}
            public void onTextChanged(CharSequence x, int a, int b, int c) {}
            public void afterTextChanged(Editable e) {
                try { prefs.edit().putFloat(FakeLocation.P_RADIUS_KM, Math.max(0.1f, Float.parseFloat(e.toString()))).apply(); } catch (Exception ignored) {}
            }
        });
        rad.addView(km, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        root.addView(rad);
        root.addView(text("Random picks a new place each time the fake location switches on."));

        root.addView(header("Which apps"));
        root.addView(spinnerFor(FakeLocation.WHO, FakeLocation.P_WHO, 0));
        Button apps = new Button(this);
        Runnable label = () -> {
            int n = AllowList.get(prefs, FakeLocation.P_APPS).size();
            apps.setText("Listed apps: " + (n == 0 ? "none" : n + (n == 1 ? " app" : " apps")));
        };
        label.run();
        apps.setOnClickListener(v -> pickAppsFor("Listed apps (location)", FakeLocation.P_APPS, label));
        root.addView(apps);

        root.addView(header("Now"));
        gpsLast = mono();
        root.addView(gpsLast);
        return root;
    }

    private void setFakePoint(double la, double lo) {
        prefs.edit().putLong(FakeLocation.P_LAT, Double.doubleToLongBits(la)).putLong(FakeLocation.P_LON, Double.doubleToLongBits(lo)).apply();
        org.osmdroid.util.GeoPoint g = new org.osmdroid.util.GeoPoint(la, lo);
        pin.setPosition(g);
        map.invalidate();
        gpsPoint.setText("Point: " + FakeLocation.fmt(la, lo));
    }

    private Spinner spinnerFor(String[] items, String key, int def) {
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        sp.setSelection(prefs.getInt(key, def));
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> pa, View v, int pos, long id) {
                if (prefs.getInt(key, def) != pos) prefs.edit().putInt(key, pos).apply();
            }
            public void onNothingSelected(AdapterView<?> pa) {}
        });
        return sp;
    }

    /** Dropdown: how mic and camera get blocked, with an explanation that follows the choice. */
    private LinearLayout methodPicker() {
        LinearLayout box = column();
        box.setPadding(0, dp(8), 0, dp(4));
        TextView t = text("How to block mic & camera");
        t.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(t);
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, MicCam.METHODS);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        TextView desc = text("");
        desc.setAlpha(0.8f);
        int cur = MicCam.method(prefs);
        sp.setSelection(cur);
        desc.setText(MicCam.DESCRIPTIONS[cur]);
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> pa, View v, int pos, long id) {
                prefs.edit().putInt(MicCam.P_METHOD, pos).apply();
                desc.setText(MicCam.DESCRIPTIONS[pos]);
            }
            public void onNothingSelected(AdapterView<?> pa) {}
        });
        box.addView(sp);
        box.addView(desc);
        return box;
    }

    private LinearLayout ruleRow(String label, String key, int def) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView t = text(label);
        t.setTextSize(15);
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, AdRules.LABELS);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        sp.setSelection(prefs.getInt(key, def));
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (prefs.getInt(key, def) == pos) return;
                prefs.edit().putInt(key, pos).apply();
                // rule changed: apply it right away if the switch is on
                if (prefs.getBoolean(AdRules.P_ENABLED, false))
                    new Thread(() -> AdRules.apply(getApplicationContext(), true)).start();
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        row.addView(t, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        row.addView(sp);
        return row;
    }

    // ---------- shared ----------
    // ---------- Settings backup / restore (⋮ menu) ----------
    private static final int REQ_BACKUP = 41, REQ_RESTORE = 42, TOAST_DETAIL = 43;

    @Override
    public boolean onCreateOptionsMenu(android.view.Menu m) {
        m.add(0, TOAST_DETAIL, 0, "Toast detail…");
        m.add(0, REQ_BACKUP, 1, "Back up settings…");
        m.add(0, REQ_RESTORE, 2, "Restore settings…");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(android.view.MenuItem item) {
        if (item.getItemId() == TOAST_DETAIL) {
            int current = prefs.getInt(Toaster.P_DETAIL, 0);
            if (current < 0 || current >= Toaster.OPTIONS.length) current = 0;
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Privacy status toast detail")
                    .setSingleChoiceItems(Toaster.OPTIONS, current, (dialog, which) -> {
                        prefs.edit().putInt(Toaster.P_DETAIL, which).apply();
                        dialog.dismiss();
                        Toaster.show(this, "🔇 Example app hears silence", "🔇 Mic silenced", "🔇");
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return true;
        }
        if (item.getItemId() == REQ_BACKUP) {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, Backup.fileName()), REQ_BACKUP);
            return true;
        }
        if (item.getItemId() == REQ_RESTORE) {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain", "application/octet-stream"}), REQ_RESTORE);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri uri = data.getData();
        if (req == REQ_BACKUP) {
            new Thread(() -> { String r = Backup.save(getApplicationContext(), uri); runOnUiThread(() -> Toast.makeText(this, r, Toast.LENGTH_LONG).show()); }).start();
        } else if (req == REQ_RESTORE) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Restore settings?")
                    .setMessage("Your current settings will be replaced by the ones in this backup.")
                    .setPositiveButton("Restore", (d, w) -> new Thread(() -> {
                        String r = Backup.restore(getApplicationContext(), uri);
                        runOnUiThread(() -> {
                            Toast.makeText(this, r, Toast.LENGTH_LONG).show();
                            if (r.startsWith("✓")) recreate(); // redraw every tab with the restored values
                        });
                    }).start())
                    .setNegativeButton("Cancel", null)
                    .show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        WatchService.sync(this);
        refresh();
        statusPage.refresh();
        if (map != null) map.onResume();
        if (adsNow != null) { adsNow.removeCallbacks(adsNowTick); adsNow.post(adsNowTick); }
    }

    @Override
    protected void onPause() {
        if (map != null) map.onPause();
        if (adsNow != null) adsNow.removeCallbacks(adsNowTick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeBinderReceivedListener(binderListener);
        Shizuku.removeRequestPermissionResultListener(permListener);
        prefs.unregisterOnSharedPreferenceChangeListener(logListener);
        for (SharedPreferences.OnSharedPreferenceChangeListener l : switchListeners) prefs.unregisterOnSharedPreferenceChangeListener(l);
        super.onDestroy();
    }

    private Switch featureSwitch(String label, String key) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextSize(16);
        sw.setPadding(0, dp(8), 0, dp(8));
        sw.setChecked(prefs.getBoolean(key, false));
        sw.setOnCheckedChangeListener((v, on) -> {
            if (FakeLocation.P_ENABLED.equals(key) && !on) {
                FakeLocation.disable(this);
            } else {
                prefs.edit().putBoolean(key, on).commit();
            }
            if (on) askNotifAndBattery();
            WatchService.sync(this);
        });
        // follow changes made elsewhere (e.g. the Quick Settings tile)
        SharedPreferences.OnSharedPreferenceChangeListener l = (sp, k) -> {
            if (key.equals(k)) runOnUiThread(() -> { boolean v = sp.getBoolean(key, false); if (sw.isChecked() != v) sw.setChecked(v); });
        };
        switchListeners.add(l);
        prefs.registerOnSharedPreferenceChangeListener(l);
        return sw;
    }
    private final java.util.List<SharedPreferences.OnSharedPreferenceChangeListener> switchListeners = new java.util.ArrayList<>();

    private Button button(String label, java.util.function.Supplier<String> work) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setOnClickListener(v -> new Thread(() -> {
            work.get();
            runOnUiThread(this::refresh);
        }).start());
        return btn;
    }

    private void askNotifAndBattery() {
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 2);
        PowerManager pm = getSystemService(PowerManager.class);
        if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {}
        }
    }

    private void refresh() {
        lockLast.setText(prefs.getString(Actions.P_LAST, "(never)"));
        adsLast.setText(prefs.getString(AdRules.P_LAST, "(never)"));
        if (gpsLast != null) gpsLast.setText(prefs.getString(FakeLocation.P_LAST, "(not started yet)"));
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView text(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setLineSpacing(dp(2), 1f);
        return v;
    }

    private TextView mono() {
        TextView v = new TextView(this);
        v.setTypeface(Typeface.MONOSPACE);
        v.setTextIsSelectable(true);
        return v;
    }

    private TextView header(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextSize(19);
        v.setPadding(0, dp(22), 0, dp(8));
        return v;
    }

    private CheckBox check(String label, String key) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setChecked(prefs.getBoolean(key, true));
        cb.setOnCheckedChangeListener((v, on) -> prefs.edit().putBoolean(key, on).apply());
        return cb;
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
}
