package com.privacylock;

import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.LinearLayout;

final class Ui {
    private Ui() {}

    static void surface(View view, int color, int inset) {
        float density = view.getResources().getDisplayMetrics().density;
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(view.getContext().getColor(color));
        shape.setCornerRadius(18 * density);
        view.setBackgroundTintList(null);
        view.setBackground(shape);
        int padding = Math.round(inset * density);
        view.setPadding(padding, padding, padding, padding);
    }

    static void card(LinearLayout parent, View view) {
        surface(view, R.color.panel, 14);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Math.round(10 * view.getResources().getDisplayMetrics().density);
        parent.addView(view, lp);
    }
}
