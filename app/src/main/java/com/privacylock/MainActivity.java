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
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    // Keep the saved IDs of surviving pages across upgrades.
    private static final int[] PAGE_IDS = {0, 1, 4, 5};
    private final Button[] nav = new Button[PAGE_IDS.length];
    private View[] pages;
    private TextView status, lockLast;
    private SharedPreferences prefs;
    private AppsPage appsPage;
    private ScrollView gpsPage;
    private StatusPage statusPage;
    private int pad;

    private final Shizuku.OnRequestPermissionResultListener permListener = (code, res) -> runOnUiThread(() -> { refresh(); statusPage.refresh(); });
    private final Shizuku.OnBinderReceivedListener binderListener = () -> runOnUiThread(() -> { refresh(); statusPage.refresh(); });
    private final SharedPreferences.OnSharedPreferenceChangeListener stateListener = (sp, key) -> {
        if (Actions.P_LAST.equals(key) || FakeLocation.P_LAST.equals(key)) runOnUiThread(this::refresh);
        if (key != null && key.startsWith("block_mode_")) WatchService.sync(this);
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = Actions.prefs(this);
        pad = dp(16);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets bars = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(outer);

        status = new Button(this);
        status.setText("Checking setup…");
        status.setTextColor(getColor(R.color.accent));
        status.setOnClickListener(v -> showTab(0));
        outer.addView(status);

        statusPage = new StatusPage(this);
        statusPage.setOnShowStatus(() -> showTab(0));
        statusPage.setOnSummary(sum -> status.setText(sum + "   ›"));
        gpsPage = new ScrollView(this);
        appsPage = new AppsPage(this);
        pages = new View[]{statusPage, page(buildLockPage()), gpsPage, appsPage};
        for (View page : pages)
            outer.addView(page, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout tabs = new LinearLayout(this);
        tabs.setBackgroundColor(getColor(R.color.panel));
        tabs.setPadding(dp(8), dp(6), dp(8), dp(6));
        String[] titles = {"Status", "Lock", "GPS", "Apps"};
        int[] icons = {R.drawable.nav_status, R.drawable.nav_lock, R.drawable.nav_gps, R.drawable.nav_apps};
        for (int i = 0; i < nav.length; i++) {
            int id = PAGE_IDS[i];
            Button item = nav[i] = new Button(this);
            item.setText(titles[i]);
            item.setTextSize(13);
            item.setCompoundDrawablesWithIntrinsicBounds(0, icons[i], 0, 0);
            item.setCompoundDrawablePadding(dp(4));
            item.setOnClickListener(v -> showTab(id));
            tabs.addView(item, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        }
        outer.addView(tabs);
        showTab(prefs.getInt("tab2", 0));

        Shizuku.addBinderReceivedListenerSticky(binderListener);
        Shizuku.addRequestPermissionResultListener(permListener);
        prefs.registerOnSharedPreferenceChangeListener(stateListener);
    }

    static int pageIndex(int tab) {
        int selected = 0;
        for (int i = 0; i < PAGE_IDS.length; i++)
            if (PAGE_IDS[i] == tab) selected = i;
        return selected;
    }

    private void showTab(int tab) {
        int selected = pageIndex(tab);
        tab = PAGE_IDS[selected];
        prefs.edit().putInt("tab2", tab).apply();
        status.setVisibility(tab == 0 ? View.GONE : View.VISIBLE);
        if (tab == 4 && map == null) {
            LinearLayout content = buildGpsPage();
            content.setPadding(pad, dp(8), pad, pad);
            gpsPage.addView(content);
            refresh();
        }
        if (tab == 5) appsPage.load();
        for (int i = 0; i < nav.length; i++) {
            boolean active = i == selected;
            pages[i].setVisibility(active ? View.VISIBLE : View.GONE);
            Button item = nav[i];
            item.setSelected(active);
            item.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            Ui.surface(item, active ? R.color.highlight : R.color.panel, 8);
            item.setTextColor(getColor(active ? R.color.accent : R.color.nav_text));
            item.setCompoundDrawableTintList(item.getTextColors());
        }
        syncMap();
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
        LinearLayout group;
        root.addView(featureSwitch("Block sensors on lock", Actions.P_ENABLED));

        group = column();
        Ui.card(root, group);
        group.addView(header("Where to apply"));
        group.addView(text("Leave this list empty to apply on every lock. Add Wi-Fi networks to limit blocking to those places."));
        group.addView(new SsidList(this, prefs, Actions.P_SSID));

        group = column();
        Ui.card(root, group);
        group.addView(header("Sensors and exceptions"));
        group.addView(check("Location", Actions.P_LOC));
        group.addView(methodPicker());
        group.addView(check("Camera access", Actions.P_CAM));
        group.addView(check("Microphone access", Actions.P_MIC));
        group.addView(check("On unlock, restore only sensors blocked by Privacy Pilot", Actions.P_RESTORE));
        group.addView(check("Turn the microphone on when a call rings (also on the lock screen), and never turn it off during a call", Actions.P_CALLS));

        group = column();
        Ui.card(root, group);
        group.addView(header("Allowed apps"));
        group.addView(text("When one of these apps is opened, its toggle is turned back on (e.g. your phone app turns the microphone on, also for an incoming call). It stays on until the next lock at home."));
        for (int i = 0; i < AllowList.KEYS.length; i++) group.addView(allowButton(i));

        group = column();
        Ui.card(root, group);
        group.addView(header("Virtual blocking"));
        Switch vb = new Switch(this);
        vb.setText("Use virtual blocking");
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
        group.addView(vb);
        group.addView(text("Pause all rules here. Turning one sensor back on while paused leaves the others off. Add Mic block, Camera block and Location block from Quick Settings → Edit."));
        for (int i = 0; i < BlockList.KEYS.length; i++) group.addView(sensorCard(i));
        Button popupPermission = new Button(this);
        popupPermission.setAllCaps(false);
        popupPermission.setText("Enable privacy choice popups");
        popupPermission.setOnClickListener(v -> startActivity(new android.content.Intent(
                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + getPackageName()))));
        group.addView(popupPermission);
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
        group.addView(clearChoices);

        group.addView(text("Allow display over other apps to show privacy choices. Blocking remains active while a choice is pending."));

        group.addView(text("Rules apply to the foreground app. Phone calls keep mic access. Choose Cancel if Android asks to unblock a sensor. For location, grant mock access and choose a point under GPS."));
        group.addView(button("Restore mic and camera access now", () -> BlockList.releaseAll(getApplicationContext())));

        group = column();
        Ui.card(root, group);
        group.addView(header("Manual controls"));
        group.addView(button("Turn off now (skips Wi-Fi check)", () -> Actions.lockdown(getApplicationContext(), true)));
        group.addView(button("Turn all back on now", () -> Actions.restore(getApplicationContext(), false)));

        group = column();
        Ui.card(root, group);
        group.addView(header("Last run"));
        lockLast = mono();
        group.addView(lockLast);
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
        LinearLayout group;
        root.addView(featureSwitch("Use fake location", FakeLocation.P_ENABLED));
        group = column();
        Ui.card(root, group);
        group.addView(text("Keep Android location on. The foreground app decides which location all apps receive."));
        Button grant = new Button(this);
        grant.setText("Grant mock location (via Shizuku)");
        grant.setOnClickListener(v -> new Thread(() -> {
            boolean ok = FakeLocation.grantMock(getApplicationContext()) && AllowList.grantUsageAccess(getApplicationContext());
            runOnUiThread(() -> Toast.makeText(this, ok ? "✓ Privacy Pilot is now the mock location app" : "✗ Couldn't grant: is Shizuku running?", Toast.LENGTH_LONG).show());
        }).start());
        group.addView(grant);

        group = column();
        Ui.card(root, group);
        group.addView(header("Location mode"));
        Spinner mode = spinnerFor(FakeLocation.MODES, FakeLocation.P_MODE, 0);
        group.addView(mode);
        TextView hint = text("");
        group.addView(hint);
        Button radius = new Button(this);
        radius.setOnClickListener(v -> editRadius(radius));
        updateRadius(radius);
        group.addView(radius);
        Button timer = new Button(this);
        timer.setOnClickListener(v -> chooseInterval(timer));
        updateInterval(timer);
        group.addView(timer);
        gpsLive = text("");
        gpsLive.setTypeface(Typeface.DEFAULT_BOLD);
        gpsLive.setPadding(0, dp(10), 0, dp(6));
        group.addView(gpsLive);
        shuffle = new Button(this);
        shuffle.setText("Pick another point now");
        shuffle.setEnabled(false);
        shuffle.setOnClickListener(v -> startService(new Intent(this, WatchService.class)
                .setAction(WatchService.SHUFFLE)));
        group.addView(shuffle);

        group = column();
        Ui.card(root, group);
        LinearLayout pointCard = group;
        TextView pointTitle = header("Fixed point");
        group.addView(pointTitle);
        String[] hints = {
                "Stay at the exact coordinates you choose below.",
                "Pick a point within the radius of the map pin.",
                "Pick near one of 40 cities. Consecutive rotations use different cities.",
                "Pick anywhere on Earth, including oceans."
        };
        mode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View v, int pos, long id) {
                if (prefs.getInt(FakeLocation.P_MODE, 0) != pos)
                    prefs.edit().putInt(FakeLocation.P_MODE, pos).apply();
                hint.setText(hints[pos]);
                boolean fixed = pos == LocationPlan.FIXED;
                boolean nearby = pos == LocationPlan.NEARBY;
                pointCard.setVisibility(fixed || nearby ? View.VISIBLE : View.GONE);
                pointTitle.setText(fixed ? "Fixed point" : "Center of the area");
                radius.setVisibility(nearby ? View.VISIBLE : View.GONE);
                timer.setVisibility(fixed ? View.GONE : View.VISIBLE);
                shuffle.setVisibility(fixed ? View.GONE : View.VISIBLE);
            }
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        group.addView(text("Tap the map to move the point. Drag and pinch to move around."));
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
        group.addView(map, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(320)));
        gpsPoint = mono();
        gpsPoint.setText("Point: " + FakeLocation.fmt(lat, lon));
        group.addView(gpsPoint);

        LinearLayout coords = new LinearLayout(this);
        EditText typed = new EditText(this);
        typed.setSingleLine();
        typed.setHint("or type: 25.2048, 55.2708");
        Button go = new Button(this);
        go.setText("Set");
        go.setOnClickListener(v -> {
            String[] parts = typed.getText().toString().trim().split("[,\\s]+");
            try {
                if (parts.length != 2) throw new NumberFormatException();
                double la = Double.parseDouble(parts[0]), lo = Double.parseDouble(parts[1]);
                if (!Double.isFinite(la) || !Double.isFinite(lo) || Math.abs(la) > 90 || Math.abs(lo) > 180) throw new NumberFormatException();
                setFakePoint(la, lo);
                map.getController().animateTo(new org.osmdroid.util.GeoPoint(la, lo));
            } catch (Exception e) {
                Toast.makeText(this, "Type latitude, longitude, e.g. 25.2048, 55.2708", Toast.LENGTH_SHORT).show();
            }
        });
        coords.addView(typed, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        coords.addView(go);
        group.addView(coords);

        group = column();
        Ui.card(root, group);
        group.addView(header("Which apps"));
        group.addView(spinnerFor(FakeLocation.WHO, FakeLocation.P_WHO, 0));
        Button apps = new Button(this);
        Runnable label = () -> {
            int n = AllowList.get(prefs, FakeLocation.P_APPS).size();
            apps.setText("Listed apps: " + (n == 0 ? "none" : n + (n == 1 ? " app" : " apps")));
        };
        label.run();
        apps.setOnClickListener(v -> pickAppsFor("Listed apps (location)", FakeLocation.P_APPS, label));
        group.addView(apps);

        group = column();
        Ui.card(root, group);
        group.addView(header("Last session event"));
        gpsLast = mono();
        group.addView(gpsLast);
        return root;
    }

    private TextView gpsLive;
    private Button shuffle;
    private final Runnable updateGps = new Runnable() {
        @Override public void run() {
            if (!mapActive) return;
            String point = FakeLocation.current;
            String status = point == null ? "No mock location active" : point;
            if (FakeLocation.nextChange > 0 && FakeLocation.delivering) {
                long left = FakeLocation.nextChange - android.os.SystemClock.elapsedRealtime();
                status += "\nNext change in " + android.text.format.DateUtils.formatElapsedTime(
                        Math.max(0, (left + 999) / 1000));
            }
            gpsLive.setText(status);
            shuffle.setEnabled(FakeLocation.delivering);
            gpsLive.postDelayed(this, 1000);
        }
    };

    private void updateRadius(Button button) {
        button.setText("Radius · " + prefs.getFloat(FakeLocation.P_RADIUS_KM, 5f) + " km");
    }

    private void editRadius(Button button) {
        EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setText(String.valueOf(prefs.getFloat(FakeLocation.P_RADIUS_KM, 5f)));
        input.selectAll();
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Radius in kilometers").setView(input)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", null).show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                float km = Float.parseFloat(input.getText().toString().replace(',', '.'));
                if (!Float.isFinite(km) || km < 0.1f || km > LocationPlan.MAX_RADIUS)
                    throw new NumberFormatException();
                prefs.edit().putFloat(FakeLocation.P_RADIUS_KM, km).apply();
                updateRadius(button);
                dialog.dismiss();
            } catch (NumberFormatException e) { input.setError("Enter 0.1 to 20,000 km"); }
        });
    }

    private static final String[] TIME_UNITS = {"Seconds", "Minutes", "Hours"};

    private void updateInterval(Button button) {
        long ms = prefs.getLong(FakeLocation.P_INTERVAL, 0);
        if (ms < 1000 || ms > LocationPlan.MAX_INTERVAL) {
            button.setText("Change · Once per session");
            return;
        }
        int unit = ms % 3600000 == 0 ? 2 : ms % 60000 == 0 ? 1 : 0;
        long amount = ms / LocationPlan.intervalMillis(1, unit);
        String name = TIME_UNITS[unit].toLowerCase(java.util.Locale.ROOT);
        button.setText("Change every " + amount + " " + (amount == 1 ? name.substring(0, name.length() - 1) : name));
    }

    private void saveInterval(Button button, long ms) {
        prefs.edit().putLong(FakeLocation.P_INTERVAL, ms).apply();
        updateInterval(button);
    }

    private void chooseInterval(Button button) {
        String[] options = {"Once per session", "10 seconds", "30 seconds", "1 minute",
                "5 minutes", "15 minutes", "1 hour", "6 hours", "Custom…"};
        long[] seconds = {0, 10, 30, 60, 300, 900, 3600, 21600};
        new android.app.AlertDialog.Builder(this).setTitle("Change location")
                .setItems(options, (d, i) -> {
                    if (i == seconds.length) customInterval(button);
                    else saveInterval(button, seconds[i] * 1000);
                }).setNegativeButton("Cancel", null).show();
    }

    private void customInterval(Button button) {
        LinearLayout form = column();
        form.setPadding(pad, pad, pad, 0);
        EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("Whole number");
        Spinner units = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, TIME_UNITS);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        units.setAdapter(adapter);
        long ms = prefs.getLong(FakeLocation.P_INTERVAL, 0);
        if (ms > 0) {
            int unit = ms % 3600000 == 0 ? 2 : ms % 60000 == 0 ? 1 : 0;
            units.setSelection(unit);
            input.setText(String.valueOf(ms / LocationPlan.intervalMillis(1, unit)));
            input.selectAll();
        }
        form.addView(input);
        form.addView(units);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Change location every…").setView(form)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", null).show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                long value = Long.parseLong(input.getText().toString());
                saveInterval(button, LocationPlan.intervalMillis(value, units.getSelectedItemPosition()));
                dialog.dismiss();
            } catch (IllegalArgumentException e) {
                input.setError("Enter a whole interval from 1 second to 365 days");
            }
        });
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
        int selected = prefs.getInt(key, def);
        sp.setSelection(selected >= 0 && selected < items.length ? selected : def);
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
        resumed = true;
        syncMap();
    }

    private boolean resumed, mapActive;

    private void syncMap() {
        boolean visible = resumed && gpsPage.getVisibility() == View.VISIBLE;
        if (map == null || visible == mapActive) return;
        mapActive = visible;
        gpsLive.removeCallbacks(updateGps);
        if (visible) {
            map.onResume();
            updateGps.run();
        } else map.onPause();
    }

    @Override
    protected void onPause() {
        resumed = false;
        syncMap();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeBinderReceivedListener(binderListener);
        Shizuku.removeRequestPermissionResultListener(permListener);
        prefs.unregisterOnSharedPreferenceChangeListener(stateListener);
        for (SharedPreferences.OnSharedPreferenceChangeListener l : switchListeners) prefs.unregisterOnSharedPreferenceChangeListener(l);
        super.onDestroy();
    }

    private Switch featureSwitch(String label, String key) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextSize(16);
        Ui.surface(sw, R.color.highlight, 16);
        sw.setTypeface(Typeface.DEFAULT_BOLD);
        sw.setSwitchPadding(dp(10));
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
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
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
        v.setTextColor(getColor(R.color.accent));
        v.setTextSize(19);
        v.setPadding(0, 0, 0, dp(8));
        return v;
    }

    private CheckBox check(String label, String key) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setMinHeight(dp(48));
        cb.setChecked(prefs.getBoolean(key, true));
        cb.setOnCheckedChangeListener((v, on) -> prefs.edit().putBoolean(key, on).apply());
        return cb;
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
}
