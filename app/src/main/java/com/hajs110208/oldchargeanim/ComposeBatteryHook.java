package com.hajs110208.oldchargeanim;

import android.content.Context;
import android.view.View;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 8.5 의 상태바/키가드/QS 배터리는 Compose 의 SamsungBatteryKt.SamsungBattery 로 그려진다.
 * 이 컴포저블을 건너뛰고, 같은 자리에 AndroidView 로 6.1 스타일 뷰(LegacyBatteryView)를 넣는다.
 *
 *   SamsungBattery(vm, Function0, Modifier, BatteryTheme, HomeStatusBarViewModel, Composer, int, int)
 *   AndroidView(Function1 factory, Modifier, Function1 update, Composer, int, int)
 *
 * 실패하면 원래 컴포저블이 그대로 실행되며, 오류가 반복되면 후킹을 스스로 끈다.
 */
final class ComposeBatteryHook {

    private static final String TAG = "[OldChargeAnim] ";
    private static final int MAX_FAILURES = 3;

    private static final AtomicInteger FAILURES = new AtomicInteger();

    private ComposeBatteryHook() {}

    static void install(final ClassLoader cl) {
        final Class<?> kt;
        try {
            kt = cl.loadClass("com.android.systemui.battery.SamsungBatteryKt");
        } catch (ClassNotFoundException e) {
            return; // One UI 8.0 은 Compose 배터리가 없고 BatteryIconHook 만으로 충분하다
        }
        try {
            Class<?> av = cl.loadClass("androidx.compose.ui.viewinterop.AndroidView_androidKt");
            final Class<?> fn1 = cl.loadClass("kotlin.jvm.functions.Function1");
            final Object unit = cl.loadClass("kotlin.Unit").getField("INSTANCE").get(null);

            Method target = null;
            for (Method m : av.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (m.getName().equals("AndroidView") && p.length == 6 && p[0] == fn1
                        && p[2] == fn1 && p[4] == int.class && p[5] == int.class) {
                    target = m;
                }
            }
            if (target == null) {
                XposedBridge.log(TAG + "AndroidView(6 args) not found; compose battery not replaced");
                return;
            }
            final Method androidView = target;

            XposedBridge.hookAllMethods(kt, "SamsungBattery", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (FAILURES.get() >= MAX_FAILURES) {
                        return; // 원래 컴포저블 사용
                    }
                    try {
                        Object[] a = param.args;
                        if (a == null || a.length != 8) {
                            return;
                        }
                        final Object modifier = a[2];
                        final String theme = String.valueOf(a[3]);
                        Object composer = a[5];

                        Object factory = fn(fn1, new Fn() {
                            @Override
                            public Object invoke(Object arg) {
                                try {
                                    return new LegacyBatteryView((Context) arg);
                                } catch (Throwable t) {
                                    FAILURES.incrementAndGet();
                                    XposedBridge.log(TAG + "battery view create failed: " + t);
                                    return new View((Context) arg);
                                }
                            }
                        });
                        Object update = fn(fn1, new Fn() {
                            @Override
                            public Object invoke(Object arg) {
                                try {
                                    if (arg instanceof LegacyBatteryView) {
                                        // BatteryTheme.Dark = 어두운 배경 -> 흰색 아이콘, Light = 밝은 배경 -> 어두운 아이콘
                                        ((LegacyBatteryView) arg).setLightIcons("Dark".equals(theme));
                                    }
                                } catch (Throwable t) {
                                    FAILURES.incrementAndGet();
                                }
                                return unit;
                            }
                        });

                        androidView.invoke(null, factory, modifier, update, composer, 0, 0);
                        param.setResult(null); // 원래 SamsungBattery 생략
                    } catch (Throwable t) {
                        FAILURES.incrementAndGet();
                        XposedBridge.log(TAG + "compose battery replace failed: " + t);
                    }
                }
            });
            try {
                Class<?> ext = cl.loadClass("com.android.systemui.shade.SamsungShadeHeaderControllerExt");
                XposedBridge.hookAllConstructors(ext, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        LegacyBatteryView.registerShadeExt(param.thisObject);
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "shade header hook failed: " + t);
            }
            try {
                Class<?> dispatcher = cl.loadClass(
                        "com.android.systemui.statusbar.phone.DarkIconDispatcherImpl");
                XposedBridge.hookAllConstructors(dispatcher, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            int id = param.args != null && param.args.length > 0
                                    && param.args[0] instanceof Integer ? (Integer) param.args[0] : 0;
                            LegacyBatteryView.registerDispatcher(param.thisObject, id, cl);
                        } catch (Throwable ignored) {
                            // 시계 기반 대체 경로 사용
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "dark dispatcher hook failed: " + t);
            }
            try {
                Class<?> clock = cl.loadClass("com.android.systemui.statusbar.policy.Clock");
                XposedBridge.hookAllConstructors(clock, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            LegacyBatteryView.registerClock((android.widget.TextView) param.thisObject);
                        } catch (Throwable ignored) {
                            // 시계를 못 찾으면 DarkIconDispatcher 값 사용
                        }
                    }
                });
                XposedBridge.hookAllMethods(clock, "onDarkChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object[] a = param.args;
                            LegacyBatteryView.onDark((java.util.ArrayList<?>) a[0], (Integer) a[2], cl);
                        } catch (Throwable ignored) {
                            // 틴트 동기화 실패 시 기본 색 사용
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "clock tint hook failed: " + t);
            }
            XposedBridge.log(TAG + "compose battery hooked (6.1 style view)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "compose battery hook failed: " + t);
        }
    }

    /** 이전 충전 애니메이션에 필요하므로 배터리 아이콘 설정과 관계없이 적용한다. */
    static void keepStatusBarOnCharge(final ClassLoader cl) {
        final Class<?> inter;
        try {
            inter = cl.loadClass(
                    "com.android.systemui.statusbar.pipeline.shared.domain.interactor.SamsungHomeStatusBarInteractor");
        } catch (ClassNotFoundException e) {
            return; // One UI 8.0 에는 이 흐름이 없다
        }
        try {
            // 충전기를 꽂았을 때 상태표시줄을 일시적으로 숨기는 흐름을 항상 false 로 대체
            XposedBridge.hookAllConstructors(inter, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Class<?> sfk = cl.loadClass("kotlinx.coroutines.flow.StateFlowKt");
                        Class<?> fk = cl.loadClass("kotlinx.coroutines.flow.FlowKt");
                        Object mutable = sfk.getMethod("MutableStateFlow", Object.class)
                                .invoke(null, Boolean.FALSE);
                        Object readonly = fk.getMethod("asStateFlow",
                                cl.loadClass("kotlinx.coroutines.flow.MutableStateFlow"))
                                .invoke(null, mutable);
                        java.lang.reflect.Field f = param.thisObject.getClass()
                                .getField("shouldHideStatusBarForChargingVI");
                        f.setAccessible(true);
                        f.set(param.thisObject, readonly);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "keep status bar on charge failed: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "charging status bar hook failed: " + t);
        }
    }

    private interface Fn {
        Object invoke(Object arg);
    }

    private static Object fn(Class<?> fn1, final Fn impl) {
        return Proxy.newProxyInstance(fn1.getClassLoader(), new Class<?>[]{fn1},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method m, Object[] args) {
                        switch (m.getName()) {
                            case "invoke":
                                return impl.invoke(args[0]);
                            case "equals":
                                return proxy == args[0];
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            default:
                                return "OldChargeAnimFn";
                        }
                    }
                });
    }
}
