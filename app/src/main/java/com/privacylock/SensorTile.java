package com.privacylock;

import android.content.SharedPreferences;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public abstract class SensorTile extends TileService {
    public static final class Mic extends SensorTile { public Mic() { super(0); } }
    public static final class Camera extends SensorTile { public Camera() { super(1); } }
    public static final class Location extends SensorTile { public Location() { super(2); } }

    private final int index;
    SensorTile(int index) { this.index = index; }

    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (p, key) -> {
        if (BlockList.ruleChanged(key)) update();
    };

    @Override public void onStartListening() {
        Actions.prefs(this).registerOnSharedPreferenceChangeListener(listener);
        update();
    }

    @Override public void onStopListening() {
        Actions.prefs(this).unregisterOnSharedPreferenceChangeListener(listener);
    }

    @Override public void onClick() {
        if (isLocked()) { unlockAndRun(this::toggle); return; }
        toggle();
    }

    private void toggle() {
        SharedPreferences p = Actions.prefs(this);
        BlockList.setSensor(this, index, !BlockList.active(p, index));
        update();
    }

    private void update() {
        Tile tile = getQsTile();
        if (tile == null) return;
        SharedPreferences p = Actions.prefs(this);
        boolean on = BlockList.active(p, index);
        String state = on ? BlockList.scope(p, index) : "Off";
        tile.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setSubtitle(state);
        tile.setStateDescription(state);
        tile.updateTile();
    }
}
