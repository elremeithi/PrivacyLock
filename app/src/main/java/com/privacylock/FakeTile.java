package com.privacylock;

import android.content.SharedPreferences;
import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile: turns fake location on/off. */
public class FakeTile extends TileService {
    private static final String[] SHORT = {"Fixed point", "Random nearby", "Random city"};

    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (p, key) -> {
        if ("tile_fake_active".equals(key) || FakeLocation.P_ENABLED.equals(key)
                || FakeLocation.P_MODE.equals(key)) update();
    };

    @Override public void onStartListening() {
        Actions.prefs(this).registerOnSharedPreferenceChangeListener(listener);
        update();
    }

    @Override public void onStopListening() {
        Actions.prefs(this).unregisterOnSharedPreferenceChangeListener(listener);
    }

    @Override public void onClick() {
        SharedPreferences p = Actions.prefs(this);
        if (FakeLocation.delivering || p.getBoolean(FakeLocation.P_ENABLED, false)) {
            FakeLocation.disable(this);
        } else {
            p.edit().putBoolean(FakeLocation.P_ENABLED, true).apply();
            WatchService.sync(this);
        }
        update();
    }

    private void update() {
        Tile t = getQsTile();
        if (t == null) return;
        SharedPreferences p = Actions.prefs(this);
        boolean on = FakeLocation.delivering;
        boolean enabled = p.getBoolean(FakeLocation.P_ENABLED, false);
        int m = p.getInt(FakeLocation.P_MODE, 0);
        t.setIcon(Icon.createWithResource(this, R.drawable.ic_tile_fakeloc));
        t.setLabel("Fake location");
        t.setSubtitle(on ? SHORT[Math.max(0, Math.min(2, m))] : (enabled ? "Waiting for fake location" : "Off"));
        t.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.updateTile();
    }
}
