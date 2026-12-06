package com.hajs110208.oldchargeanim;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * SystemUI의 충전 애니메이션 스타일을 항상 ChargingViStyle.Old(이전 One UI 방식)로 강제하고,
 * 상태표시줄 배터리 아이콘을 One UI 6.1 스타일로 바꾼다 (BatteryIconHook).
 *
 * 분석한 SystemUI 구조 (com.android.systemui.power.feature.charginganimation):
 *   ChargingAnimationController$buildBatteryInputsFlow$1
 *       -> PowerUiRune.CHARGING_VI_NOW_BAR 가 false 면 "OLD_CHARGING_ANIMATION" -> ChargingViStyle.Old
 *       -> new ChargingAnimationController.BatteryInputs(..., ChargingViStyle)
 *   ChargingAnimationController$buildSnapshotWithUiFlow$1
 *       -> new AnimationSnapshot(..., batteryInputs.viStyle)
 *   Old 스타일은 OverlayType.Old -> ChargerAnimationView(Lottie charging_l*.json) 로 표시된다.
 *
 * PowerUiRune.CHARGING_VI_NOW_BAR 는 static final 이라 값을 바꾸기 불안정하므로,
 * 스타일 값이 전달되는 두 생성자의 인자를 Old 로 바꿔치기한다.
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "[OldChargeAnim] ";
    private static final String PKG = "com.android.systemui";
    private static final String BASE = "com.android.systemui.power.feature.charginganimation.";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!PKG.equals(lpparam.packageName)) {
            return;
        }
        try {
            final ClassLoader cl = lpparam.classLoader;
            final Class<?> styleClass = XposedHelpers.findClass(BASE + "ChargingViStyle", cl);
            final Object oldStyle = XposedHelpers.getStaticObjectField(styleClass, "Old");

            XC_MethodHook forceOld = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object[] args = param.args;
                    if (args == null) {
                        return;
                    }
                    for (int i = 0; i < args.length; i++) {
                        Object a = args[i];
                        if (a != null && a.getClass() == styleClass && a != oldStyle) {
                            args[i] = oldStyle;
                        }
                    }
                }
            };

            hookConstructors(cl, BASE + "ChargingAnimationController$BatteryInputs", forceOld);
            hookConstructors(cl, BASE + "AnimationSnapshot", forceOld);
            XposedBridge.log(TAG + "hooked, charging style forced to Old");
        } catch (Throwable t) {
            // SystemUI 버전이 달라 클래스가 없으면 조용히 무시 (부팅에 영향 없음)
            XposedBridge.log(TAG + "hook failed: " + t);
        }

        // 상태표시줄 배터리 아이콘 (One UI 6.1 스타일) - 위 기능과 독립적으로 동작
        BatteryIconHook.install(lpparam.classLoader);
    }

    private static void hookConstructors(ClassLoader cl, String className, XC_MethodHook hook) {
        try {
            Class<?> c = XposedHelpers.findClass(className, cl);
            XposedBridge.hookAllConstructors(c, hook);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "skip " + className + ": " + t);
        }
    }
}
