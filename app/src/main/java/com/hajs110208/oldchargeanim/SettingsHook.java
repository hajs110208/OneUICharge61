package com.hajs110208.oldchargeanim;

import android.content.Context;

import java.lang.reflect.Field;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 설정 앱(알림 > 상태표시줄 화면)의 "배터리 잔량 표시" 스위치를 되살린다.
 *
 * 스위치(show_battery_percent)와 컨트롤러는 새 버전에도 그대로 있고 display_battery_percentage 를 읽고 쓴다.
 * 다만 getAvailabilityStatus() 가 One UI 8.0(ro.build.version.oneui 80000)보다 높으면
 * UNSUPPORTED_ON_DEVICE 를 반환해 숨겨지므로, 이 결과만 이전 버전의 값으로 바꾼다.
 * One UI 8.0 에서는 원래 스위치가 보이므로 결과를 그대로 둔다.
 */
final class SettingsHook {

    static final String PKG = "com.android.settings";

    private static final String TAG = "[OldChargeAnim] ";
    private static final String CONTROLLER =
            "com.samsung.android.settings.notification.StatusBarBatteryPercentageController";

    // BasePreferenceController 상수
    private static final int AVAILABLE = 0;
    private static final int UNSUPPORTED_ON_DEVICE = 3;
    private static final int DISABLED_DEPENDENT_SETTING = 5;

    private SettingsHook() {}

    static void install(final ClassLoader cl) {
        try {
            XposedBridge.hookAllMethods(cl.loadClass(CONTROLLER), "getAvailabilityStatus",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            // 원래 배터리 아이콘은 이 값을 쓰지 않으므로 6.1 아이콘을 쓸 때만 표시한다
                            if (Integer.valueOf(UNSUPPORTED_ON_DEVICE).equals(param.getResult())
                                    && ModuleOptions.read(ModulePrefs.LEGACY_BATTERY)) {
                                // 원래 코드도 DeX 에서는 스위치를 비활성화한다
                                param.setResult(isDesktopMode(param.thisObject, cl)
                                        ? DISABLED_DEPENDENT_SETTING : AVAILABLE);
                            }
                        }
                    });
            XposedBridge.log(TAG + "settings hooked (battery percentage switch)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "settings hook failed: " + t);
        }
    }

    private static boolean isDesktopMode(Object controller, ClassLoader cl) {
        try {
            Field f = controller.getClass().getDeclaredField("mContext");
            f.setAccessible(true);
            return (Boolean) cl.loadClass("com.android.settings.Utils")
                    .getMethod("isDesktopModeEnabled", Context.class)
                    .invoke(null, f.get(controller));
        } catch (Throwable t) {
            return false;
        }
    }
}
