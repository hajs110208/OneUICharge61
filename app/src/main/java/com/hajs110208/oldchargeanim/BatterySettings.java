package com.hajs110208.oldchargeanim;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.provider.Settings;

/** 배터리 표시와 관련된 삼성 설정값. */
final class BatterySettings {

    /** 6.1 의 "배터리 잔량(%) 표시". 새 SystemUI 는 읽지 않는다. 값이 없으면 표시(6.1 과 같음). */
    private static final String SHOW_PERCENT = "display_battery_percentage";
    /** 설정의 배터리 아이콘 표시. 1 이 아니면 아이콘 없이 숫자만 표시한다. */
    private static final String SHOW_ICON = "show_battery_background";
    /** 상태표시줄에서 숨길 슬롯 목록 (Good Lock QuickStar 등). */
    private static final String HIDE_LIST = "icon_blacklist";

    private BatterySettings() {}

    static boolean showIcon(Context c) {
        return Settings.System.getInt(c.getContentResolver(), SHOW_ICON, 1) == 1;
    }

    /** 아이콘을 숨기면 원래 SystemUI 처럼 잔량 숫자는 항상 남긴다. */
    static boolean showPercent(Context c) {
        return !showIcon(c)
                || Settings.System.getInt(c.getContentResolver(), SHOW_PERCENT, 1) != 0;
    }

    /** 배터리 전체가 숨김 목록에 있는지. (StatusBarIconController.getIconHideList 와 같은 규칙) */
    static boolean isHidden(Context c) {
        Resources res = c.getResources();
        String pkg = c.getPackageName();
        int slotId = res.getIdentifier("status_bar_battery_icon", "string", pkg);
        String slot = slotId != 0 ? res.getString(slotId) : "battery_icon";

        String list = Settings.Secure.getString(c.getContentResolver(), HIDE_LIST);
        String[] hidden;
        if (list != null) {
            hidden = list.split(",");
        } else {
            int id = res.getIdentifier("config_statusBarIconsToExclude", "array", pkg);
            hidden = id != 0 ? res.getStringArray(id) : new String[0];
        }
        for (String s : hidden) {
            if (slot.equals(s)) {
                return true;
            }
        }
        return false;
    }

    static void observe(Context c, ContentObserver observer) {
        ContentResolver cr = c.getContentResolver();
        cr.registerContentObserver(Settings.System.getUriFor(SHOW_PERCENT), false, observer);
        cr.registerContentObserver(Settings.System.getUriFor(SHOW_ICON), false, observer);
        cr.registerContentObserver(Settings.Secure.getUriFor(HIDE_LIST), false, observer);
    }
}
