package com.hajs110208.oldchargeanim;

import android.content.Context;
import android.provider.Settings;

import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;

/** 후킹된 프로세스에서 읽은 설정값. */
final class ModuleOptions {

    private static final String TAG = "[OldChargeAnim] ";

    private static volatile Context sContext;

    static volatile boolean powerSave = true;
    static volatile boolean volte = true;
    static volatile boolean bluetooth = true;
    static volatile boolean alarm = true;

    private ModuleOptions() {}

    /** Application 이 만들어지는 중이라 currentApplication() 이 아직 없을 때 쓸 컨텍스트를 알려 준다. */
    static void setContext(Context context) {
        sContext = context;
    }

    /**
     * 저장된 값을 바로 읽는다. 읽지 못하면 기본값.
     * XSharedPreferences 는 파일 권한 때문에 조용히 기본값만 돌려주는 경우가 있어,
     * SystemUI 가 저장해 둔 Settings.Global 값을 먼저 본다.
     */
    static boolean read(String key) {
        try {
            Context c = context();
            if (c != null) {
                Boolean saved = ModulePrefs.parse(Settings.Global.getString(
                        c.getContentResolver(), ModulePrefs.STATE_KEY), key);
                if (saved != null) {
                    return saved;
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "saved options unavailable: " + t);
        }
        boolean def = ModulePrefs.defaultValue(key);
        try {
            return new XSharedPreferences(ModulePrefs.PACKAGE, ModulePrefs.FILE).getBoolean(key, def);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "option read failed (" + key + "): " + t);
            return def;
        }
    }

    /** 설정 화면이 보낸 값을 저장한다. (SystemUI 에서만 호출. 시스템 설정 쓰기 권한이 필요) */
    static void save(Context c, String state) {
        if (state == null) {
            return;
        }
        try {
            Settings.Global.putString(c.getContentResolver(), ModulePrefs.STATE_KEY, state);
            XposedBridge.log(TAG + "options saved: " + state);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "options save failed: " + t);
        }
    }

    private static Context context() throws Exception {
        if (sContext == null) {
            sContext = (Context) Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
        }
        return sContext;
    }

    /** 아이콘 설정을 다시 읽는다. 바뀐 값이 있으면 true. */
    static boolean loadIcons() {
        boolean newPowerSave = read(ModulePrefs.POWER_SAVE);
        boolean newVolte = read(ModulePrefs.VOLTE);
        boolean newBluetooth = read(ModulePrefs.BLUETOOTH);
        boolean newAlarm = read(ModulePrefs.ALARM);
        boolean changed = newPowerSave != powerSave || newVolte != volte
                || newBluetooth != bluetooth || newAlarm != alarm;
        powerSave = newPowerSave;
        volte = newVolte;
        bluetooth = newBluetooth;
        alarm = newAlarm;
        return changed;
    }
}
