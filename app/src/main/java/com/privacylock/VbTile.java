package com.privacylock;

import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile: virtual blocking on/off. */
public class VbTile extends TileService {
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener listener =
            (p, key) -> { if (BlockList.P_ON.equals(key)) update(); };

    @Override public void onStartListening() {
        Actions.prefs(this).registerOnSharedPreferenceChangeListener(listener);
        update();
    }

    @Override public void onStopListening() {
        Actions.prefs(this).unregisterOnSharedPreferenceChangeListener(listener);
    }

    @Override public void onClick() {
        BlockList.setEnabled(this, !BlockList.enabled(Actions.prefs(this)));
        update();
    }

    private void update() {
        Tile t = getQsTile();
        if (t == null) return;
        boolean on = BlockList.enabled(Actions.prefs(this));
        t.setIcon(Icon.createWithResource(this, R.drawable.ic_tile_vblock));
        t.setLabel("Virtual block");
        t.setSubtitle(on ? "On" : "Off");
        t.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.updateTile();
    }
}
