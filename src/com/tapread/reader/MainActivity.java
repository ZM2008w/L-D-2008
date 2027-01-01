package com.tapread.reader;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.AdapterView;
import android.widget.Switch;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        Button a11yBtn = (Button) findViewById(R.id.a11y_status);
        a11yBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_SETTINGS));
                }
            }
        });

        final SharedPreferences sp = getSharedPreferences("tapread_settings", MODE_PRIVATE);
        final Button masterToggle = (Button) findViewById(R.id.master_toggle);
        styleMasterToggle(masterToggle, sp.getBoolean("master_enabled", true));
        masterToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean now = sp.getBoolean("master_enabled", true);
                boolean next = !now;
                sp.edit().putBoolean("master_enabled", next).apply();
                styleMasterToggle(masterToggle, next);
            }
        });

        Switch hintSwitch = (Switch) findViewById(R.id.hint_switch);
        hintSwitch.setChecked(sp.getBoolean("hint_enabled", true));
        hintSwitch.setOnCheckedChangeListener(new Switch.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                sp.edit().putBoolean("hint_enabled", isChecked).apply();
            }
        });

        Switch pillSwitch = (Switch) findViewById(R.id.pill_switch);
        pillSwitch.setChecked(sp.getBoolean("pill_style", true));
        pillSwitch.setOnCheckedChangeListener(new Switch.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                sp.edit().putBoolean("pill_style", isChecked).apply();
            }
        });

        Switch speakLock = (Switch) findViewById(R.id.speak_lock_switch);
        speakLock.setChecked(sp.getBoolean("speak_on_lock", false));
        speakLock.setOnCheckedChangeListener(new Switch.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                sp.edit().putBoolean("speak_on_lock", isChecked).apply();
            }
        });

        Switch leaveCont = (Switch) findViewById(R.id.leave_continue_switch);
        leaveCont.setChecked(sp.getBoolean("continue_on_leave", true));
        leaveCont.setOnCheckedChangeListener(new Switch.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                sp.edit().putBoolean("continue_on_leave", isChecked).apply();
            }
        });

        Switch debugSwitch = (Switch) findViewById(R.id.debug_switch);
        debugSwitch.setChecked(sp.getBoolean("debug_info", false));
        debugSwitch.setOnCheckedChangeListener(new Switch.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                sp.edit().putBoolean("debug_info", isChecked).apply();
            }
        });

        final TextView idleLabel = (TextView) findViewById(R.id.scroll_idle_label);
        SeekBar idleSeek = (SeekBar) findViewById(R.id.scroll_idle_seek);
        final int curIdle = sp.getInt("scroll_idle", 350);
        idleSeek.setProgress(Math.max(0, Math.min(curIdle - 200, 1800)));
        idleLabel.setText("滑动让行：" + curIdle + " 毫秒无滑动就恢复点读（越小恢复越快）");
        SeekBar.OnSeekBarChangeListener idleListener = new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int ms = progress + 200;
                idleLabel.setText("滑动让行：" + ms + " 毫秒无滑动就恢复点读（越小恢复越快）");
                sp.edit().putInt("scroll_idle", ms).apply();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        };
        idleSeek.setOnSeekBarChangeListener(idleListener);

        Switch ocrSwitch = (Switch) findViewById(R.id.ocr_button_switch);
        ocrSwitch.setChecked(sp.getBoolean("ocr_button_enabled", false));
        ocrSwitch.setOnCheckedChangeListener(new Switch.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                sp.edit().putBoolean("ocr_button_enabled", isChecked).apply();
            }
        });

        Spinner transDir = (Spinner) findViewById(R.id.trans_dir_spinner);
        ArrayAdapter<CharSequence> dirAdapter = ArrayAdapter.createFromResource(this,
                R.array.trans_dir_options, R.layout.spinner_item);
        dirAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        transDir.setAdapter(dirAdapter);
        transDir.setSelection(Math.max(0, Math.min(2, sp.getInt("trans_dir", 0))));
        transDir.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                sp.edit().putInt("trans_dir", position).apply();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        Spinner transEng = (Spinner) findViewById(R.id.trans_engine_spinner);
        ArrayAdapter<CharSequence> engAdapter = ArrayAdapter.createFromResource(this,
                R.array.trans_engine_options, R.layout.spinner_item);
        engAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        transEng.setAdapter(engAdapter);
        int curEng = sp.contains("trans_engine") ? sp.getInt("trans_engine", 0)
                : (sp.getBoolean("trans_primary_ms", true) ? 0 : 1);
        transEng.setSelection(Math.max(0, Math.min(2, curEng)));
        transEng.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                sp.edit().putInt("trans_engine", position).apply();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        EditText baiduAppid = (EditText) findViewById(R.id.baidu_appid_edit);
        baiduAppid.setText(sp.getString("baidu_appid", ""));
        baiduAppid.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                sp.edit().putString("baidu_appid", s.toString().trim()).apply();
            }
        });

        EditText baiduKey = (EditText) findViewById(R.id.baidu_key_edit);
        baiduKey.setText(sp.getString("baidu_key", ""));
        baiduKey.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                sp.edit().putString("baidu_key", s.toString().trim()).apply();
            }
        });

        EditText niuKey = (EditText) findViewById(R.id.niu_key_edit);
        niuKey.setText(sp.getString("niu_key", ""));
        niuKey.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                sp.edit().putString("niu_key", s.toString().trim()).apply();
            }
        });

        setupSection(R.id.read_header, R.id.read_content, R.id.read_arrow);
        setupSection(R.id.trans_header, R.id.trans_content, R.id.trans_arrow);
        setupSection(R.id.other_header, R.id.other_content, R.id.other_arrow);

        setupSecret((EditText) findViewById(R.id.niu_key_edit), (TextView) findViewById(R.id.niu_key_eye));
        setupSecret((EditText) findViewById(R.id.baidu_appid_edit), (TextView) findViewById(R.id.baidu_appid_eye));
        setupSecret((EditText) findViewById(R.id.baidu_key_edit), (TextView) findViewById(R.id.baidu_key_eye));

        final Switch hideIcon = (Switch) findViewById(R.id.hide_icon_switch);
        hideIcon.setChecked(!isLauncherEnabled());
        hideIcon.setOnCheckedChangeListener(new Switch.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                setLauncherEnabled(!isChecked);
            }
        });

        final TextView blSummary = (TextView) findViewById(R.id.blacklist_summary);
        updateBlacklistSummary(blSummary, sp);
        Button blBtn = (Button) findViewById(R.id.blacklist_btn);
        blBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBlacklistPicker();
                updateBlacklistSummary((TextView) findViewById(R.id.blacklist_summary),
                        getSharedPreferences("tapread_settings", MODE_PRIVATE));
            }
        });
    }

    /** 密钥框默认显示成圆点，点右边“显示/隐藏”才临时露出原文 */
    private void setupSecret(final EditText edit, final TextView eye) {
        if (edit == null || eye == null) return;
        edit.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        eye.setText("显示");
        eye.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean hidden = edit.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod;
                if (hidden) {
                    edit.setTransformationMethod(null);
                    eye.setText("隐藏");
                } else {
                    edit.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
                    eye.setText("显示");
                }
                try {
                    edit.setSelection(edit.getText().length());
                } catch (Exception e) {
                }
            }
        });
    }

    private void setupSection(int headerId, final int contentId, final int arrowId) {
        View header = findViewById(headerId);
        final View content = findViewById(contentId);
        final TextView arrow = (TextView) findViewById(arrowId);
        if (header == null || content == null) return;
        header.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean show = content.getVisibility() != View.VISIBLE;
                content.setVisibility(show ? View.VISIBLE : View.GONE);
                if (arrow != null) arrow.setText(show ? "▲" : "▼");
            }
        });
    }

    private android.content.ComponentName launcherEntry() {
        return new android.content.ComponentName(this, "com.tapread.reader.LauncherEntry");
    }

    private boolean isLauncherEnabled() {
        try {
            int st = getPackageManager().getComponentEnabledSetting(launcherEntry());
            return st != android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    && st != android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
        } catch (Exception e) {
            return true;
        }
    }

    private void setLauncherEnabled(boolean enabled) {
        try {
            getPackageManager().setComponentEnabledSetting(launcherEntry(),
                    enabled ? android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                            : android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP);
        } catch (Exception e) {
        }
    }

    private android.graphics.drawable.GradientDrawable roundBg(int color, int radiusDp) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusDp * getResources().getDisplayMetrics().density);
        return d;
    }

    private void styleMasterToggle(Button b, boolean on) {
        if (b == null) return;
        b.setText(on ? R.string.master_on : R.string.master_off);
        b.setBackground(roundBg(on ? 0xFFC98E8E : 0xFF8A6F6F, 26));
        b.setTextColor(0xFFFFFFFF);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateA11yStatus();
    }

    private boolean isAccessibilityEnabled() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            String me = getPackageName() + "/" + TapReadService.class.getName();
            String me2 = getPackageName() + "/.TapReadService";
            for (String part : enabled.split(":")) {
                if (part.equalsIgnoreCase(me) || part.equalsIgnoreCase(me2)) return true;
            }
        } catch (Exception e) {
        }
        return false;
    }

    private void updateA11yStatus() {
        Button a11yBtn = (Button) findViewById(R.id.a11y_status);
        if (a11yBtn == null) return;
        boolean on = isAccessibilityEnabled();
        a11yBtn.setText(on ? R.string.a11y_on : R.string.a11y_off);
        a11yBtn.setBackground(roundBg(on ? 0xFFC98E8E : 0xFFD09A6A, 26));
        a11yBtn.setTextColor(0xFFFFFFFF);
    }

    private void updateBlacklistSummary(TextView tv, SharedPreferences sp) {
        if (tv == null) return;
        boolean inited = sp.getBoolean("allowlist_inited", false);
        if (!inited) {
            tv.setText(R.string.blacklist_empty);
            return;
        }
        int n = sp.getStringSet("allowlist", new java.util.HashSet<String>()).size();
        if (n == 0) {
            tv.setText("没有选择任何应用：全部不能朗读");
        } else {
            tv.setText("已选 " + n + " 个应用可以朗读，其余的不显示、不能朗读");
        }
    }

    private void showBlacklistPicker() {
        final SharedPreferences sp = getSharedPreferences("tapread_settings", MODE_PRIVATE);
        final java.util.Set<String> saved = new java.util.HashSet<String>(
                sp.getStringSet("allowlist", new java.util.HashSet<String>()));
        final java.util.List<String> pkgs = new java.util.ArrayList<String>();
        final java.util.List<String> names = new java.util.ArrayList<String>();

        // 第一项固定是桌面，方便把主屏幕也排除掉
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            java.util.List<android.content.pm.ResolveInfo> hs =
                    getPackageManager().queryIntentActivities(home, 0);
            if (hs != null && !hs.isEmpty()) {
                pkgs.add(hs.get(0).activityInfo.packageName);
                names.add("桌面（主屏幕）");
            }
        } catch (Exception e) {
        }

        java.util.TreeMap<String, String> map = new java.util.TreeMap<String, String>();
        try {
            Intent it = new Intent(Intent.ACTION_MAIN);
            it.addCategory(Intent.CATEGORY_LAUNCHER);
            java.util.List<android.content.pm.ResolveInfo> ris =
                    getPackageManager().queryIntentActivities(it, 0);
            if (ris != null) {
                for (android.content.pm.ResolveInfo ri : ris) {
                    String p = ri.activityInfo.packageName;
                    if (p.equals(getPackageName())) continue;
                    if (pkgs.contains(p)) continue;
                    String label = "";
                    try {
                        label = ri.loadLabel(getPackageManager()).toString();
                    } catch (Exception e) {
                        label = p;
                    }
                    if (!map.containsKey(label)) map.put(label, p);
                }
            }
        } catch (Exception e) {
        }
        for (java.util.Map.Entry<String, String> en : map.entrySet()) {
            names.add(en.getKey());
            pkgs.add(en.getValue());
        }

        final boolean[] checked = new boolean[pkgs.size()];
        for (int i = 0; i < pkgs.size(); i++) {
            checked[i] = saved.contains(pkgs.get(i));
        }

        final java.util.List<Integer> visible = new java.util.ArrayList<Integer>();
        final int[] filterMode = new int[]{0};   // 0 全部，1 已启用（已勾选），2 未启用（未勾选）
        final String[] searchText = new String[]{""};

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(6), dp(18), 0);

        final EditText searchEdit = new EditText(this);
        searchEdit.setHint("搜索应用名");
        searchEdit.setSingleLine(true);
        searchEdit.setTextSize(15);
        root.addView(searchEdit, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setPadding(0, dp(4), 0, dp(4));
        final Button fAll = new Button(this);
        final Button fEnabled = new Button(this);
        final Button fDisabled = new Button(this);
        stylePickerButton(fAll, true);
        stylePickerButton(fEnabled, false);
        stylePickerButton(fDisabled, false);
        fAll.setText("全部");
        fEnabled.setText("已启用");
        fDisabled.setText("未启用");
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        flp.setMargins(0, 0, dp(8), 0);
        filterRow.addView(fAll, flp);
        filterRow.addView(fEnabled, new LinearLayout.LayoutParams(flp));
        filterRow.addView(fDisabled, new LinearLayout.LayoutParams(flp));
        root.addView(filterRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final LinearLayout toolRow = new LinearLayout(this);
        toolRow.setOrientation(LinearLayout.HORIZONTAL);
        toolRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        toolRow.setPadding(0, 0, 0, dp(2));
        final TextView countView = new TextView(this);
        countView.setTextSize(13);
        toolRow.addView(countView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        final Button selectAll = new Button(this);
        stylePickerButton(selectAll, true);
        selectAll.setText("全选");
        toolRow.addView(selectAll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(toolRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final android.widget.ListView listView = new android.widget.ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        root.addView(listView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Math.min(dp(360), (int) (getResources().getDisplayMetrics().heightPixels * 0.42f))));

        final android.widget.BaseAdapter adapter = new android.widget.BaseAdapter() {
            @Override
            public int getCount() {
                return visible.size();
            }

            @Override
            public Object getItem(int position) {
                return visible.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                android.widget.CheckBox cb;
                if (convertView instanceof android.widget.CheckBox) {
                    cb = (android.widget.CheckBox) convertView;
                } else {
                    cb = new android.widget.CheckBox(MainActivity.this);
                }
                cb.setOnCheckedChangeListener(null);
                final int idx = visible.get(position);
                cb.setText(names.get(idx));
                cb.setTextSize(16);
                cb.setPadding(dp(8), dp(10), dp(8), dp(10));
                cb.setChecked(checked[idx]);
                cb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                        checked[idx] = isChecked;
                        updatePickerSummary(countView, selectAll, checked, visible);
                    }
                });
                return cb;
            }
        };
        listView.setAdapter(adapter);

        final Runnable refresh = new Runnable() {
            @Override
            public void run() {
                visible.clear();
                String q = searchText[0];
                for (int i = 0; i < pkgs.size(); i++) {
                    if (filterMode[0] == 1 && !checked[i]) continue;
                    if (filterMode[0] == 2 && checked[i]) continue;
                    if (q.length() > 0) {
                        String nm = names.get(i).toLowerCase();
                        String pk = pkgs.get(i).toLowerCase();
                        if (!nm.contains(q) && !pk.contains(q)) continue;
                    }
                    visible.add(i);
                }
                adapter.notifyDataSetChanged();
                updatePickerFilterButtons(fAll, fEnabled, fDisabled, filterMode[0]);
                updatePickerSummary(countView, selectAll, checked, visible);
            }
        };

        fAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                filterMode[0] = 0;
                refresh.run();
            }
        });
        fEnabled.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                filterMode[0] = 1;
                refresh.run();
            }
        });
        fDisabled.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                filterMode[0] = 2;
                refresh.run();
            }
        });
        searchEdit.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                searchText[0] = s == null ? "" : s.toString().trim().toLowerCase();
                refresh.run();
            }
        });
        selectAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (visible.isEmpty()) return;
                boolean allChecked = true;
                for (int i = 0; i < visible.size(); i++) {
                    if (!checked[visible.get(i)]) {
                        allChecked = false;
                        break;
                    }
                }
                boolean target = !allChecked;
                for (int i = 0; i < visible.size(); i++) {
                    checked[visible.get(i)] = target;
                }
                adapter.notifyDataSetChanged();
                updatePickerSummary(countView, selectAll, checked, visible);
            }
        });

        refresh.run();

        new android.app.AlertDialog.Builder(this)
                .setTitle("勾选可以朗读的应用")
                .setView(root)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        java.util.Set<String> out = new java.util.HashSet<String>();
                        for (int i = 0; i < pkgs.size(); i++) {
                            if (checked[i]) out.add(pkgs.get(i));
                        }
                        sp.edit().putStringSet("allowlist", out)
                                .putBoolean("allowlist_inited", true).apply();
                        updateBlacklistSummary((TextView) findViewById(R.id.blacklist_summary), sp);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void stylePickerButton(Button b, boolean active) {
        if (b == null) return;
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        b.setBackground(roundBg(active ? 0xFFC98E8E : 0xFF8A6F6F, 14));
        b.setTextColor(0xFFFFFFFF);
    }

    private void updatePickerFilterButtons(Button all, Button enabled, Button disabled, int mode) {
        stylePickerButton(all, mode == 0);
        stylePickerButton(enabled, mode == 1);
        stylePickerButton(disabled, mode == 2);
    }

    private void updatePickerSummary(TextView countView, Button selectAll,
                                     boolean[] checked, java.util.List<Integer> visible) {
        int selected = 0;
        for (int i = 0; i < checked.length; i++) {
            if (checked[i]) selected++;
        }
        if (countView != null) {
            countView.setText("已选 " + selected + " / 共 " + checked.length + " 个");
        }
        boolean allChecked = !visible.isEmpty();
        for (int i = 0; i < visible.size(); i++) {
            if (!checked[visible.get(i)]) {
                allChecked = false;
                break;
            }
        }
        if (selectAll != null) {
            selectAll.setEnabled(!visible.isEmpty());
            selectAll.setText(!visible.isEmpty() && allChecked ? "取消全选" : "全选");
        }
    }

}
