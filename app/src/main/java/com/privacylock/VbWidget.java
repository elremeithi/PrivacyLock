package com.privacylock;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Home screen widget: tap to switch virtual blocking on/off. */
public class VbWidget extends AppWidgetProvider {
    static final String ACTION_TOGGLE = "com.privacylock.VB_TOGGLE";

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { draw(c, m, ids); }

    @Override public void onReceive(Context c, Intent i) {
        if (ACTION_TOGGLE.equals(i.getAction())) {
            BlockList.setEnabled(c, !BlockList.enabled(Actions.prefs(c)));
            return;
        }
        super.onReceive(c, i);
    }

    static void updateAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        draw(c, m, m.getAppWidgetIds(new ComponentName(c, VbWidget.class)));
    }

    private static void draw(Context c, AppWidgetManager m, int[] ids) {
        if (ids == null || ids.length == 0) return;
        boolean on = BlockList.enabled(Actions.prefs(c));
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_vb);
        v.setTextViewText(R.id.vb_state, on ? "ON" : "OFF");
        v.setInt(R.id.vb_root, "setBackgroundResource", on ? R.drawable.widget_bg_on : R.drawable.widget_bg_off);
        Intent t = new Intent(c, VbWidget.class).setAction(ACTION_TOGGLE);
        v.setOnClickPendingIntent(R.id.vb_root, PendingIntent.getBroadcast(c, 0, t,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        m.updateAppWidget(ids, v);
    }
}
