package com.privacylock;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

final class AppsPage extends LinearLayout {
    private static final String[] SENSORS = {"Mic", "Camera", "Location"};
    private static final String[] CHOICES = {"Ask", "Allow", "Block"};
    private final SharedPreferences prefs;
    private final PackageManager pm;
    private final ArrayList<App> all = new ArrayList<>(), shown = new ArrayList<>();
    private final AppAdapter adapter = new AppAdapter();
    private final TextView count;
    private final Button applySelected;
    private final java.util.Set<String> selected = new java.util.HashSet<>();
    private String search = "";
    private int appType = 0;
    private int generation;

    private static final class App {
        final String pkg, label;
        final ApplicationInfo info;
        App(ApplicationInfo info, String label) {
            this.info = info;
            this.pkg = info.packageName;
            this.label = label;
        }
    }

    AppsPage(Context c) {
        super(c);
        prefs = Actions.prefs(c);
        pm = c.getPackageManager();
        setOrientation(VERTICAL);
        int pad = dp(16);
        setPadding(pad, dp(8), pad, 0);
        LinearLayout header = new LinearLayout(c);
        header.setOrientation(VERTICAL);
        TextView title = new TextView(c);
        title.setText("App privacy choices");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title);

        TextView help = new TextView(c);
        help.setText("Choose a sensor to change its rule. Ask follows your settings. Android permissions still apply.");
        help.setPadding(0, dp(5), 0, dp(5));
        header.addView(help);

        EditText query = new EditText(c);
        query.setSingleLine(true);
        query.setHint("Search by app or package");
        query.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        query.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                search = s.toString().trim().toLowerCase(Locale.ROOT);
                filter();
            }
            public void afterTextChanged(Editable e) {}
        });
        header.addView(query);
        android.widget.RadioGroup filters = new android.widget.RadioGroup(c);
        filters.setOrientation(HORIZONTAL);
        String[] filterNames = {"All", "User", "System"};
        for (int i = 0; i < filterNames.length; i++) {
            final int type = i;
            android.widget.RadioButton option = new android.widget.RadioButton(c);
            option.setId(View.generateViewId());
            option.setText(filterNames[i]);
            option.setMinHeight(dp(48));
            option.setOnClickListener(v -> {
                appType = type;
                filter();
            });
            filters.addView(option, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            if (i == 0) option.setChecked(true);
        }
        header.addView(filters);
        LinearLayout selection = new LinearLayout(c);
        Button selectAll = new Button(c);
        selectAll.setAllCaps(false);
        selectAll.setText("Select all");
        selectAll.setContentDescription("Select all apps matching the current filter and search");
        selectAll.setMinWidth(0);
        selectAll.setMinimumWidth(0);
        selectAll.setPadding(0, 0, 0, 0);
        selectAll.setOnClickListener(v -> {
            for (App app : shown) selected.add(app.pkg);
            updateSelection();
            adapter.notifyDataSetChanged();
        });
        Button selectNone = new Button(c);
        selectNone.setAllCaps(false);
        selectNone.setText("Clear");
        selectNone.setMinWidth(0);
        selectNone.setMinimumWidth(0);
        selectNone.setPadding(0, 0, 0, 0);
        selectNone.setOnClickListener(v -> {
            selected.clear();
            updateSelection();
            adapter.notifyDataSetChanged();
        });
        applySelected = new Button(c);
        applySelected.setAllCaps(false);
        applySelected.setMinWidth(0);
        applySelected.setMinimumWidth(0);
        applySelected.setPadding(0, 0, 0, 0);
        applySelected.setOnClickListener(v -> applySelection());
        selection.addView(selectAll, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        selection.addView(selectNone, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        selection.addView(applySelected, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        count = new TextView(c);
        count.setPadding(0, dp(3), 0, dp(3));
        count.setText("Loading apps…");
        applySelected.setText("Apply (0)");
        applySelected.setEnabled(false);
        header.addView(count);
        ListView list = new ListView(c);
        list.addHeaderView(header, null, false);
        list.setAdapter(adapter);
        list.setDivider(null);
        list.setDividerHeight(dp(10));
        list.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        addView(selection);
    }

    void load() {
        final int requested = ++generation;
        new Thread(() -> {
            List<App> result = new ArrayList<>();
            for (ApplicationInfo info : pm.getInstalledApplications(0)) {
                if (info.packageName.equals(getContext().getPackageName())) continue;
                String label;
                try { label = pm.getApplicationLabel(info).toString(); }
                catch (RuntimeException e) { label = info.packageName; }
                result.add(new App(info, label));
            }
            Collections.sort(result, (a, b) -> {
                int n = String.CASE_INSENSITIVE_ORDER.compare(a.label, b.label);
                return n != 0 ? n : a.pkg.compareTo(b.pkg);
            });
            post(() -> {
                if (requested != generation) return;
                all.clear();
                all.addAll(result);
                filter();
            });
        }, "load-app-choices").start();
    }

    private void filter() {
        shown.clear();
        for (App app : all)
            if (matchesType(app.info.flags, appType)
                    && (search.isEmpty() || app.label.toLowerCase(Locale.ROOT).contains(search)
                    || app.pkg.toLowerCase(Locale.ROOT).contains(search))) shown.add(app);
        java.util.Set<String> visible = new java.util.HashSet<>();
        for (App app : shown) visible.add(app.pkg);
        selected.retainAll(visible);
        updateSelection();
        adapter.notifyDataSetChanged();
    }

    private void updateSelection() {
        count.setText(shown.size() + (shown.size() == 1 ? " app" : " apps")
                + " · " + selected.size() + " selected");
        applySelected.setText("Apply (" + selected.size() + ")");
        applySelected.setEnabled(!selected.isEmpty());
    }

    private void applySelection() {
        if (selected.isEmpty()) return;
        final java.util.Set<String> targets = new java.util.HashSet<>(selected);
        String[] options = new String[SENSORS.length * CHOICES.length];
        for (int sensor = 0; sensor < SENSORS.length; sensor++)
            for (int choice = 0; choice < CHOICES.length; choice++)
                options[sensor * CHOICES.length + choice] = SENSORS[sensor] + " · " + CHOICES[choice];
        new android.app.AlertDialog.Builder(getContext())
                .setTitle("Apply to " + targets.size() + (targets.size() == 1 ? " app" : " apps"))
                .setItems(options, (dialog, which) -> {
                    int sensor = which / CHOICES.length;
                    int choice = which % CHOICES.length;
                    MicPrompt.setChoices(prefs, sensor, targets, choice);
                    selected.clear();
                    updateSelection();
                    adapter.notifyDataSetChanged();
                    android.widget.Toast.makeText(getContext(),
                            SENSORS[sensor] + " · " + CHOICES[choice] + " applied to " + targets.size()
                                    + (targets.size() == 1 ? " app" : " apps"), android.widget.Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // Updated preinstalled apps remain system apps.
    static boolean matchesType(int flags, int filter) {
        boolean system = (flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        return filter == 0 || (filter == 1 && !system) || (filter == 2 && system);
    }

    private int dp(float v) { return (int) (getResources().getDisplayMetrics().density * v + .5f); }

    private final class AppAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int pos) { return shown.get(pos); }
        public long getItemId(int pos) { return shown.get(pos).pkg.hashCode(); }

        public View getView(int pos, View recycled, ViewGroup parent) {
            App app = shown.get(pos);
            LinearLayout card = new LinearLayout(getContext());
            card.setOrientation(VERTICAL);
            Ui.surface(card, R.color.panel, 10);
            LinearLayout heading = new LinearLayout(getContext());
            heading.setGravity(Gravity.CENTER_VERTICAL);
            android.widget.CheckBox select = new android.widget.CheckBox(getContext());
            select.setContentDescription("Select " + app.label);
            select.setChecked(selected.contains(app.pkg));
            select.setOnCheckedChangeListener((button, checked) -> {
                if (checked) selected.add(app.pkg); else selected.remove(app.pkg);
                updateSelection();
            });
            heading.addView(select);
            ImageView icon = new ImageView(getContext());
            try { icon.setImageDrawable(pm.getApplicationIcon(app.info)); }
            catch (RuntimeException ignored) {}
            heading.addView(icon, new LayoutParams(dp(36), dp(36)));
            LinearLayout labels = new LinearLayout(getContext());
            labels.setOrientation(VERTICAL);
            labels.setPadding(dp(10), 0, 0, 0);
            TextView name = new TextView(getContext());
            name.setText(app.label);
            name.setTextSize(16);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            labels.addView(name);
            TextView packageName = new TextView(getContext());
            packageName.setText(app.pkg);
            packageName.setTextSize(11);
            packageName.setMaxLines(1);
            packageName.setEllipsize(android.text.TextUtils.TruncateAt.END);
            labels.addView(packageName);
            heading.addView(labels, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            card.addView(heading);

            LinearLayout controls = new LinearLayout(getContext());
            for (int i = 0; i < SENSORS.length; i++) {
                final int sensor = i;
                Button choice = new Button(getContext());
                choice.setAllCaps(false);
                choice.setMinWidth(0);
                choice.setMinimumWidth(0);
                choice.setMinHeight(dp(48));
                choice.setPadding(dp(1), dp(3), dp(1), dp(3));
                choice.setTextSize(14);
                Runnable update = () -> {
                    int state = MicPrompt.choice(prefs, sensor, app.pkg);
                    choice.setText(SENSORS[sensor] + "\n" + CHOICES[state]);
                    choice.setContentDescription(app.label + ", " + SENSORS[sensor] + ", " + CHOICES[state] + ". Tap to change");
                    choice.setTextColor(0xffe5fff4);
                    GradientDrawable surface = new GradientDrawable();
                    surface.setCornerRadius(dp(9));
                    surface.setColor(state == 1 ? 0xff115b49 : state == 2 ? 0xff643b38 : 0xff38494a);
                    choice.setBackgroundTintList(null);
                    choice.setBackground(new android.graphics.drawable.RippleDrawable(
                            android.content.res.ColorStateList.valueOf(0x668ce2c3), surface, null));
                };
                update.run();
                choice.setOnClickListener(v -> {
                    int state = MicPrompt.choice(prefs, sensor, app.pkg);
                    new android.app.AlertDialog.Builder(getContext())
                            .setTitle(app.label + " · " + SENSORS[sensor])
                            .setSingleChoiceItems(CHOICES, state, (dialog, which) -> {
                                MicPrompt.setChoice(prefs, sensor, app.pkg, which);
                                update.run();
                                dialog.dismiss();
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                });
                LayoutParams lp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
                if (i > 0) lp.leftMargin = dp(5);
                controls.addView(choice, lp);
            }
            LayoutParams cp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            cp.topMargin = dp(5);
            card.addView(controls, cp);
            return card;
        }
    }
}
