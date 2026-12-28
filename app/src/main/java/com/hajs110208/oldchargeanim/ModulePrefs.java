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

    static final String[] ALL = {
            LEGACY_BATTERY, POWER_SAVE, VOLTE, BLUETOOTH, ALARM, LEGACY_SOUNDS,
    };

    /**
     * SystemUI 가 전체 설정값을 저장해 두는 Settings.Global 키. ("이름=1;이름=0;...")
     * 권한 없이 읽을 수 있어 후킹된 모든 앱이 같은 값을 본다.
     */
    static final String STATE_KEY = "oneui61_status_bar_options";
    /** 알림에 담아 보내는 전체 설정값. 형식은 위와 같다. */
    static final String EXTRA_STATE = "state";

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

    /** 저장된 문자열에서 값을 찾는다. 없으면 null. */
    static Boolean parse(String state, String key) {
        if (state == null) {
            return null;
        }
        for (String item : state.split(";")) {
            if (item.equals(key + "=1")) {
                return Boolean.TRUE;
            }
            if (item.equals(key + "=0")) {
                return Boolean.FALSE;
            }
        }
        return null;
    }
}
