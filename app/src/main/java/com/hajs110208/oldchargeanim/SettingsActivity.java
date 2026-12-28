package com.hajs110208.oldchargeanim;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** 모듈 기능을 켜고 끄는 화면. */
public class SettingsActivity extends Activity {

    private SharedPreferences prefs;
    private boolean active;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        openPrefs();

        findViewById(R.id.inactive_notice).setVisibility(active ? View.GONE : View.VISIBLE);
        bindRow(R.id.row_battery, ModulePrefs.LEGACY_BATTERY,
                R.string.legacy_battery, R.string.legacy_battery_summary);
        bindRow(R.id.row_power_save, ModulePrefs.POWER_SAVE,
                R.string.icon_power_save, R.string.icon_power_save_summary);
        bindRow(R.id.row_volte, ModulePrefs.VOLTE,
                R.string.icon_volte, R.string.icon_volte_summary);
        bindRow(R.id.row_bluetooth, ModulePrefs.BLUETOOTH,
                R.string.icon_bluetooth, R.string.icon_bluetooth_summary);
        bindRow(R.id.row_alarm, ModulePrefs.ALARM,
                R.string.icon_alarm, R.string.icon_alarm_summary);
        bindRow(R.id.row_sounds, ModulePrefs.LEGACY_SOUNDS,
                R.string.legacy_sounds, R.string.legacy_sounds_summary);
        bindRestart();
        bindTitle();
        if (active) {
            notifySystemUi(ModulePrefs.ACTION_CHANGED); // 이전 버전에서 저장한 값도 전달되도록
        }
    }

    /**
     * LSPosed 는 활성화된 모듈 앱에서만 MODE_WORLD_READABLE 을 허용하고, 그 파일을 SystemUI 에서 읽게 해 준다.
     * 비활성 상태면 SecurityException 이 나므로 활성화 여부도 함께 알 수 있다.
     */
    @SuppressWarnings("deprecation")
    private void openPrefs() {
        try {
            prefs = getSharedPreferences(ModulePrefs.FILE, Context.MODE_WORLD_READABLE);
            active = true;
        } catch (SecurityException e) {
            prefs = getSharedPreferences(ModulePrefs.FILE, Context.MODE_PRIVATE);
            active = false;
        }
    }

    private void bindRow(int rowId, final String key, int title, int summary) {
        final View row = findViewById(rowId);
        final Switch sw = row.findViewById(R.id.row_switch);
        ((TextView) row.findViewById(R.id.row_title)).setText(title);
        ((TextView) row.findViewById(R.id.row_summary)).setText(summary);

        // 행마다 같은 id 를 쓰므로 자동 상태 복원을 끄고 저장된 값만 사용한다
        sw.setSaveEnabled(false);
        sw.setChecked(prefs.getBoolean(key, ModulePrefs.defaultValue(key)));
        row.setEnabled(active);
        sw.setEnabled(active);
        row.setAlpha(active ? 1f : 0.4f);
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Switch.class.getName());
                info.setCheckable(true);
                info.setChecked(sw.isChecked());
            }
        });
        row.setOnClickListener(v -> {
            boolean on = !sw.isChecked();
            // SystemUI 가 바로 다시 읽으므로 파일 쓰기가 끝난 뒤에 알린다
            if (prefs.edit().putBoolean(key, on).commit()) {
                sw.setChecked(on);
                notifySystemUi(ModulePrefs.ACTION_CHANGED);
            }
        });
    }

    private void bindRestart() {
        View row = findViewById(R.id.row_restart);
        row.setEnabled(active);
        row.setAlpha(active ? 1f : 0.4f);
        row.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(R.string.restart_system_ui)
                .setMessage(R.string.restart_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.restart_confirm,
                        (d, w) -> notifySystemUi(ModulePrefs.ACTION_RESTART))
                .show());
    }

    /** 전체 설정값을 함께 보낸다. SystemUI 가 저장해 두고 다른 앱도 그 값을 읽는다. */
    private void notifySystemUi(String action) {
        StringBuilder state = new StringBuilder();
        for (String key : ModulePrefs.ALL) {
            boolean on = prefs.getBoolean(key, ModulePrefs.defaultValue(key));
            state.append(key).append(on ? "=1;" : "=0;");
        }
        sendBroadcast(new Intent(action).setPackage(ModulePrefs.SYSTEM_UI)
                .putExtra(ModulePrefs.EXTRA_STATE, state.toString()));
    }

    /** One UI 처럼 스크롤하면 큰 제목이 사라지고 위쪽에 작은 제목이 나타난다. */
    private void bindTitle() {
        final ScrollView scroll = findViewById(R.id.scroll);
        final View large = findViewById(R.id.large_title);
        final View small = findViewById(R.id.small_title);
        small.setAlpha(0f);
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            float half = Math.max(1f, large.getHeight() / 2f);
            large.setAlpha(clamp(1f - y / half));
            small.setAlpha(clamp((y - half) / half));
        });
    }

    private static float clamp(float f) {
        return Math.max(0f, Math.min(1f, f));
    }
}
