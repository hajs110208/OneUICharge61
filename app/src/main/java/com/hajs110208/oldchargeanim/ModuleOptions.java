package com.hajs110208.oldchargeanim;

import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;

/** 후킹된 프로세스에서 읽은 설정값. */
final class ModuleOptions {

    static volatile boolean powerSave = true;
    static volatile boolean volte = true;
    static volatile boolean bluetooth = true;
    static volatile boolean alarm = true;

    private ModuleOptions() {}

    /** 저장된 값을 바로 읽는다. 읽지 못하면 기본값. */
    static boolean read(String key) {
        boolean def = ModulePrefs.defaultValue(key);
        try {
            return new XSharedPreferences(ModulePrefs.PACKAGE, ModulePrefs.FILE).getBoolean(key, def);
        } catch (Throwable t) {
            XposedBridge.log("[OldChargeAnim] option read failed (" + key + "): " + t);
            return def;
        }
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
