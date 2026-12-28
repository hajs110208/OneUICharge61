package com.hajs110208.oldchargeanim;

/** 설정 화면과 후킹 코드가 함께 쓰는 설정 이름. (앱 프로세스에서도 쓰므로 Xposed 클래스를 참조하지 않는다) */
final class ModulePrefs {

    static final String PACKAGE = "com.hajs110208.oldchargeanim";
    static final String FILE = "settings";

    static final String LEGACY_BATTERY = "legacy_battery";
    static final String POWER_SAVE = "icon_power_save";
    static final String VOLTE = "icon_volte";
    static final String BLUETOOTH = "icon_bluetooth";
    static final String ALARM = "icon_alarm";
    static final String LEGACY_SOUNDS = "legacy_sounds";

    static final String SYSTEM_UI = "com.android.systemui";
    /** 아래 알림을 보낼 수 있는 권한. 서명 권한이라 이 앱만 가질 수 있다. */
    static final String PERMISSION = PACKAGE + ".permission.CONTROL";
    /** 값을 바꾼 뒤 SystemUI 로 보내는 알림. */
    static final String ACTION_CHANGED = PACKAGE + ".PREFS_CHANGED";
    /** SystemUI 를 다시 시작하라는 요청. */
    static final String ACTION_RESTART = PACKAGE + ".RESTART_SYSTEM_UI";

    private ModulePrefs() {}

    /** 저장된 적이 없을 때의 값. 시스템 사운드만 꺼져 있다. */
    static boolean defaultValue(String key) {
        return !LEGACY_SOUNDS.equals(key);
    }
}
