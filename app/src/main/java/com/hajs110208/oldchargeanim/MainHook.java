package com.hajs110208.oldchargeanim;

import android.app.Application;
import android.content.Context;

import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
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
public class MainHook implements IXposedHookLoadPackage, IXposedHookZygoteInit {

    private static final String TAG = "[OldChargeAnim] ";
    private static final String PKG = "com.android.systemui";
    private static final String BASE = "com.android.systemui.power.feature.charginganimation.";

    @Override
    public void initZygote(StartupParam startupParam) {
        SoundHook.setModulePath(startupParam.modulePath);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 시스템 사운드 (범위에 들어 있는 모든 앱, 설정에서 켰을 때만 파일을 바꾼다)
        SoundHook.install(lpparam.packageName);
        SoundHook.deoptimizeCallers(lpparam.packageName, lpparam.classLoader);

        if (SettingsHook.PKG.equals(lpparam.packageName)) {
            SettingsHook.install(lpparam.classLoader);
            return;
        }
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
            hookDecision(cl);
            XposedBridge.log(TAG + "hooked, charging style forced to Old");
        } catch (Throwable t) {
            // SystemUI 버전이 달라 클래스가 없으면 조용히 무시 (부팅에 영향 없음)
            XposedBridge.log(TAG + "hook failed: " + t);
        }

        // 상태표시줄 배터리 아이콘 (One UI 6.1 스타일) - 위 기능과 독립적으로 동작
        // 화면 구성 도중에 바꾸면 위험하므로 SystemUI 가 시작할 때 한 번만 결정한다
        installBatteryOnAttach(lpparam.classLoader);
        ComposeBatteryHook.keepStatusBarOnCharge(lpparam.classLoader);

        // 절전 모드 / VoLTE 상태 아이콘 (One UI 6.1 방식)
        StatusIconHook.install(lpparam.classLoader);
    }

    /** 저장된 설정을 읽으려면 컨텍스트가 필요하므로 Application.attach() 직전(SystemUI 초기화 전)에 설치한다. */
    private static void installBatteryOnAttach(final ClassLoader cl) {
        final AtomicBoolean done = new AtomicBoolean();
        XposedBridge.hookAllMethods(Application.class, "attach", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!done.compareAndSet(false, true)) {
                    return;
                }
                ModuleOptions.setContext((Context) param.args[0]);
                boolean legacy = ModuleOptions.read(ModulePrefs.LEGACY_BATTERY);
                XposedBridge.log(TAG + "legacy battery=" + legacy
                        + ", legacy sounds=" + ModuleOptions.read(ModulePrefs.LEGACY_SOUNDS));
                if (legacy) {
                    BatteryIconHook.install(cl);
                    ComposeBatteryHook.install(cl);
                }
            }
        });
    }

    /**
     * 8.5 의 판단 로직(ChargingAnimationController$start$$inlined$map$1$2.emit)은
     * ChargingViStyle.Old 를 OverlayType 으로 매핑하지 않아 "Skip[UnknownStyle]" 로 건너뛴다.
     * (logcat: PowerUI.ChargingAnimationCtrl: Skip[UnknownStyle] ... extra=style=Old)
     * 반면 OverlayType.Old 의 재생 코드(ChargerAnimationView 인플레이트)는 그대로 남아 있으므로,
     * UnknownStyle 스킵 결정을 PLAY + OverlayType.Old 로 바꿔준다.
     */
    private static void hookDecision(ClassLoader cl) {
        try {
            Class<?> decisionCls = XposedHelpers.findClass(BASE + "ChargingAnimationDecision", cl);
            Class<?> uiActionCls = XposedHelpers.findClass(BASE + "UiAction", cl);
            Class<?> overlayCls = XposedHelpers.findClass(BASE + "OverlayType", cl);
            final Object play = XposedHelpers.getStaticObjectField(uiActionCls, "PLAY");
            final Object oldOverlay = XposedHelpers.getStaticObjectField(overlayCls, "Old");

            XposedBridge.hookAllConstructors(decisionCls, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object[] a = param.args;
                        // (UiAction, OverlayType, StopReason, SwitchReason, SkipReason, boolean, String)
                        if (a == null || a.length != 7 || a[4] == null) {
                            return;
                        }
                        if ("UnknownStyle".equals(String.valueOf(a[4]))) {
                            a[0] = play;
                            a[1] = oldOverlay;
                            a[2] = null;
                            a[3] = null;
                            a[4] = null;
                            a[5] = Boolean.TRUE; // playSound
                            a[6] = null;
                            XposedBridge.log(TAG + "UnknownStyle skip -> PLAY(Old)");
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "decision hook error: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "decision hook failed: " + t);
        }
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
