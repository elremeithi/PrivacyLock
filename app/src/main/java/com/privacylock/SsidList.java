package com.privacylock;

import android.app.Activity;
import android.content.SharedPreferences;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.ViewGroup.LayoutParams;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/** Editable list of Wi-Fi names stored one per line under a prefs key. */
final class SsidList extends LinearLayout {
    private final Activity act;
    private final SharedPreferences prefs;
    private final String key;
    private final LinearLayout rows;
    private Runnable onChange;

    SsidList(Activity act, SharedPreferences prefs, String key) {
        super(act);
        this.act = act; this.prefs = prefs; this.key = key;
        setOrientation(VERTICAL);
        rows = new LinearLayout(act);
        rows.setOrientation(VERTICAL);
        addView(rows);
        for (String s : Actions.ssids(prefs, key)) addRow(s);
        if (rows.getChildCount() == 0) addRow("");

        LinearLayout bar = new LinearLayout(act);
        Button add = new Button(act);
        add.setText("+ Add row");
        add.setOnClickListener(v -> addRow("").requestFocus());
        Button addCur = new Button(act);
        addCur.setText("+ Add current Wi-Fi");
        addCur.setOnClickListener(v -> new Thread(() -> {
            String cur = Shell.waitForBinder(3000) && Shell.hasPermission() ? Actions.currentSsid() : null;
            act.runOnUiThread(() -> addCurrent(cur));
        }).start());
        bar.addView(add, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        bar.addView(addCur, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        addView(bar);
    }

    void setOnChange(Runnable r) { onChange = r; }

    private void addCurrent(String cur) {
        if (cur == null) { Toast.makeText(act, "Not connected to Wi-Fi, or Shizuku not ready", Toast.LENGTH_SHORT).show(); return; }
        if (Actions.ssids(prefs, key).contains(cur)) { Toast.makeText(act, "\"" + cur + "\" is already added", Toast.LENGTH_SHORT).show(); return; }
        for (int i = 0; i < rows.getChildCount(); i++) {
            EditText et = field(i);
            if (et.getText().toString().trim().isEmpty()) { et.setText(cur); return; }
        }
        addRow(cur);
        save();
    }

    private EditText field(int i) {
        return (EditText) ((LinearLayout) rows.getChildAt(i)).getChildAt(0);
    }

    private EditText addRow(String value) {
        LinearLayout row = new LinearLayout(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        EditText et = new EditText(act);
        et.setSingleLine();
        et.setHint("Wi-Fi name");
        et.setText(value);
        et.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { save(); }
        });
        ImageButton del = new ImageButton(act);
        del.setImageResource(android.R.drawable.ic_menu_delete);
        del.setBackground(null);
        del.setContentDescription("Remove");
        del.setOnClickListener(v -> {
            rows.removeView(row);
            if (rows.getChildCount() == 0) addRow("");
            save();
        });
        row.addView(et, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        row.addView(del);
        rows.addView(row);
        return et;
    }

    private void save() {
        List<String> list = new ArrayList<>();
        for (int i = 0; i < rows.getChildCount(); i++) list.add(field(i).getText().toString());
        Actions.setSsids(prefs, key, list);
        if (onChange != null) onChange.run();
    }
}
