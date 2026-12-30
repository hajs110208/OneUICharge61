package com.hajs110208.oldchargeanim;

import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 상태표시줄 배터리 아이콘을 One UI 6.1 스타일(세로형 아이콘 + 왼쪽 퍼센트 텍스트)로 바꾼다.
 *
 * 8.5 SystemUI 구조 (com.android.systemui.battery):
 *   BatteryMeterView (LinearLayout) -> ImageView(mBatteryIconView) -> SamsungBatteryMeterDrawable
 *   8.5 는 가로형 아이콘이고 퍼센트를 드로어블 안에 그린다. (getBatteryPercentView() == null)
 *
 * 후킹:
 *   1) SamsungBatteryMeterDrawable.draw()               -> 6.1 방식으로 그리기 (실패 시 원래 draw)
 *   2) SamsungBatteryMeterDrawable.getIntrinsicWidth/Height -> 6.1 크기
 *   3) BatteryMeterView.scaleBatteryMeterViewsLegacy()  -> 아이콘 View 크기를 6.1 값(8x14dp)으로
 *   4) BatteryMeterView.updateShowPercent/updatePercentText/onDarkChangedLegacy
 *                                                       -> 아이콘 왼쪽 퍼센트 TextView 관리
 *
 * One UI 8.0 도 같은 View 구조지만 다음이 다르다. (sOneUi8)
 *   - "배터리 아이콘 숨김" 설정과 mNotShowBatteryBackgroundSamsungSetting 필드가 없다
 *   - 상태표시줄 시계가 Clock 이 아니다. 대신 배터리 뷰가 6.1 처럼 아이콘/글자 색을 직접 계산하므로 그 값을 쓴다
 * umok
 */
final class BatteryIconHook {

    private static final String TAG = "[OldChargeAnim] ";
    private static final String BASE = "com.android.systemui.battery.";

    private static final Map<Object, TextView> PERCENT_VIEWS = new WeakHashMap<>();
    private static final java.util.Set<TextView> CLOCKS = java.util.Collections.newSetFromMap(new WeakHashMap<TextView, Boolean>());
    private static final Map<Object, Integer> BATTERY_TINTS = new WeakHashMap<>();

    private static final String HIDE_ICON_FIELD = "mNotShowBatteryBackgroundSamsungSetting";

    /** One UI 8.0 의 BatteryMeterView 인지. install() 에서 한 번 정한다. */
    private static volatile boolean sOneUi8;

    private BatteryIconHook() {}

    static void install(ClassLoader cl) {
        try {
            Class<?> drawableCls = XposedHelpers.findClass(BASE + "SamsungBatteryMeterDrawable", cl);
            Class<?> viewCls = XposedHelpers.findClass(BASE + "BatteryMeterView", cl);

            sOneUi8 = !hasField(viewCls, HIDE_ICON_FIELD);

            hookDrawable(drawableCls);
            hookView(viewCls);
            if (!sOneUi8) {
                hookClock(cl);
            }
            XposedBridge.log(TAG + "battery icon hooked (6.1 style" + (sOneUi8 ? ", One UI 8.0)" : ")"));
        } catch (Throwable t) {
            XposedBridge.log(TAG + "battery icon hook failed: " + t);
        }
    }

    // ------------------------------------------------------------------ drawable

    private static void hookDrawable(Class<?> drawableCls) {
        XposedBridge.hookAllMethods(drawableCls, "draw", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (param.args != null && param.args.length == 1
                            && param.args[0] instanceof Canvas
                            && LegacyBatteryRenderer.draw(param.thisObject, (Canvas) param.args[0], iconColor(param.thisObject))) {
                        param.setResult(null); // 원래 draw 생략
                    }
                } catch (Throwable t) {
                    // 원래 draw 로 폴백
                }
            }
        });

        XposedBridge.hookAllMethods(drawableCls, "getIntrinsicWidth", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    param.setResult(LegacyBatteryRenderer.intrinsicWidthPx(density(param.thisObject)));
                } catch (Throwable ignored) {
                    // 원래 값 사용
                }
            }
        });

        XposedBridge.hookAllMethods(drawableCls, "getIntrinsicHeight", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    param.setResult(LegacyBatteryRenderer.intrinsicHeightPx(density(param.thisObject)));
                } catch (Throwable ignored) {
                    // 원래 값 사용
                }
            }
        });
    }

    /** 아이콘에 쓸 색. 0 이면 드로어블이 가진 원래 색을 쓴다. */
    private static int iconColor(Object drawable) throws Exception {
        if (!sOneUi8) {
            return clockColor(drawable);
        }
        return getBool(drawable, "shouldShowGrayIcon") ? getInt(drawable, "grayIconColor") : 0;
    }

    private static float density(Object drawable) throws Exception {
        Field f = drawable.getClass().getField("context");
        android.content.Context ctx = (android.content.Context) f.get(drawable);
        return ctx.getResources().getDisplayMetrics().density;
    }

    // ------------------------------------------------------------------ view

    private static void hookView(Class<?> viewCls) {
        XC_MethodHook afterLayoutScale = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                safe(() -> {
                    applyIconSize((View) param.thisObject);
                    if (sOneUi8) {
                        syncPercentView((View) param.thisObject); // 화면 배율이 바뀌면 글자 크기도 맞춘다
                    }
                });
            }
        };
        XposedBridge.hookAllMethods(viewCls, "scaleBatteryMeterViewsLegacy", afterLayoutScale);

        XC_MethodHook syncPercent = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                safe(() -> syncPercentView((View) param.thisObject));
            }
        };
        XposedBridge.hookAllMethods(viewCls, "updateShowPercent", syncPercent);
        XposedBridge.hookAllMethods(viewCls, "updatePercentText", syncPercent);
        XposedBridge.hookAllMethods(viewCls, "onDarkChangedLegacy", syncPercent);
        if (sOneUi8) {
            // 알림창 헤더처럼 onDarkChanged 를 거치지 않고 색만 바꾸는 경로도 있다
            XposedBridge.hookAllMethods(viewCls, "updateColors", syncPercent);
        }
        if (!sOneUi8) XposedBridge.hookAllMethods(viewCls, "onDarkChanged", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object[] args = param.args;
                    if (args == null || args.length < 3 || !(param.thisObject instanceof View)) return;
                    View batteryView = (View) param.thisObject;
                    int tint = (Integer) args[2];
                    java.util.ArrayList<?> areas = args[0] instanceof java.util.ArrayList
                            ? (java.util.ArrayList<?>) args[0] : null;
                    int resolved = tint;
                    try {
                        Class<?> dispatcher = batteryView.getClass().getClassLoader()
                                .loadClass("com.android.systemui.plugins.DarkIconDispatcher");
                        java.lang.reflect.Method getTint = dispatcher.getMethod(
                                "getTint", java.util.Collection.class, View.class, int.class);
                        resolved = (Integer) getTint.invoke(null, areas, batteryView, tint);
                    } catch (Throwable ignored) { }
                    applyBatteryTint(batteryView, resolved);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "battery tint callback failed: " + t);
                }
            }
        });
        XposedBridge.hookAllConstructors(viewCls, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                safe(() -> {
                    View v = (View) param.thisObject;
                    if (v instanceof LinearLayout) {
                        ((LinearLayout) v).setOrientation(LinearLayout.HORIZONTAL);
                        ((LinearLayout) v).setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    }
                    applyIconSize(v);
                    syncPercentView(v);
                });
            }
        });
    }

    /** 아이콘 ImageView 를 6.1 크기(8x14dp * ratio)로 맞춘다. */
    private static void applyIconSize(View view) throws Exception {
        ImageView icon = (ImageView) getField(view, "mBatteryIconView");
        if (icon == null) {
            return;
        }
        float ratio = getFloat(view, "mRatio");
        if (ratio <= 0f) {
            ratio = 1f;
        }
        float density = view.getResources().getDisplayMetrics().density;
        int w = LegacyBatteryRenderer.viewWidthPx(density, ratio);
        int h = LegacyBatteryRenderer.viewHeightPx(density, ratio);

        ViewGroup.LayoutParams cur = icon.getLayoutParams();
        if (cur != null && cur.width == w && cur.height == h
                && cur instanceof LinearLayout.LayoutParams
                && ((LinearLayout.LayoutParams) cur).topMargin == 0) {
            return; // 이미 적용됨 (불필요한 requestLayout 방지)
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.setMargins(0, 0, 0, 0);
        lp.gravity = Gravity.CENTER_VERTICAL;
        icon.setLayoutParams(lp);
    }

    /** 잔량 표시 설정이 켜져 있거나 배터리 아이콘을 숨겼을 때 아이콘 왼쪽에 퍼센트 TextView 를 둔다. */
    private static void syncPercentView(View view) throws Exception {
        if (!(view instanceof LinearLayout)) {
            return;
        }
        LinearLayout root = (LinearLayout) view;

        boolean notShowBg = !sOneUi8 && getBool(view, HIDE_ICON_FIELD);
        int mode = getInt(view, "mShowPercentMode");
        boolean direct = getBool(view, "mIsDirectPowerMode");
        boolean show = ((BatterySettings.showPercent(view.getContext()) && mode != 2)
                || mode == 1 || mode == 3) && !direct;

        // 설정에서 배터리 아이콘을 끄면 숫자만 남긴다
        ImageView icon = (ImageView) getField(view, "mBatteryIconView");
        if (icon != null) {
            icon.setVisibility(notShowBg && show ? View.GONE : View.VISIBLE);
        }

        TextView tv = PERCENT_VIEWS.get(view);
        if (!show) {
            if (tv != null) {
                tv.setVisibility(View.GONE);
            }
            return;
        }

        Resources res = view.getResources();
        float density = res.getDisplayMetrics().density;
        float ratio = getFloat(view, "mRatio");
        if (ratio <= 0f) {
            ratio = 1f;
        }

        if (tv == null) {
            tv = new TextView(view.getContext());
            tv.setSingleLine(true);
            tv.setIncludeFontPadding(false);
            LegacyBatteryView.applyPercentTypeface(tv);
            tv.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            // 6.1 은 배터리 뷰가 상태표시줄 높이를 채워 MATCH_PARENT 를 썼지만 8.0 은 wrap_content 라서,
            // 그대로 두면 글자가 아이콘 높이(14dp)에 갇혀 아래로 밀리고 잘린다
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER_VERTICAL;
            lp.setMarginEnd(Math.round(2f * density)); // battery_level_margin_end (6.1)
            root.addView(tv, 0, lp);
            PERCENT_VIEWS.put(view, tv);
        }
        tv.setVisibility(View.VISIBLE);

        // 글자 크기: 6.1 은 status_bar_clock_size(15dp) * ratio
        float sizePx = 15f * density;
        int id = res.getIdentifier("status_bar_clock_size", "dimen", view.getContext().getPackageName());
        if (id != 0) {
            sizePx = res.getDimensionPixelSize(id);
        }
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx * ratio);

        int level = getInt(view, "mLevel");
        tv.setText(level >= 0 ? level + "%" : "");

        if (sOneUi8) {
            tv.setTextColor(getBool(view, "mIsGrayColor")
                    ? getInt(view, "mGrayColor") : getInt(view, "mTextColor"));
            return;
        }
        Integer tint = BATTERY_TINTS.get(view);
        int color = tint != null ? tint : clockColor(view);
        if (tint == null && color == 0) color = getInt(view, "mTextColor");
        tv.setTextColor(color);
    }

    private static void hookClock(ClassLoader cl) {
        try {
            Class<?> clock = cl.loadClass("com.android.systemui.statusbar.policy.Clock");
            XposedBridge.hookAllConstructors(clock, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof TextView) {
                        CLOCKS.add((TextView) param.thisObject);
                    }
                }
            });
            XposedBridge.hookAllMethods(clock, "onDarkChanged", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof TextView) {
                        int color = ((TextView) param.thisObject).getCurrentTextColor();
                        LegacyBatteryView.setClockTextColor(color);
                        applyClockColor(color);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "clock lookup failed: " + t);
        }
    }

    private static void applyBatteryTint(View batteryView, int color) {
        BATTERY_TINTS.put(batteryView, color);
        TextView percent = PERCENT_VIEWS.get(batteryView);
        if (percent != null) percent.setTextColor(color);
        try {
            ImageView icon = (ImageView) getField(batteryView, "mBatteryIconView");
            if (icon != null) {
                Drawable drawable = icon.getDrawable();
                if (drawable != null) {
                    synchronized (BATTERY_TINTS) {
                        BATTERY_TINTS.put(drawable, color);
                    }
                    drawable.invalidateSelf();
                }
                icon.invalidate();
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "battery icon tint failed: " + t);
        }
        batteryView.invalidate();
    }

    private static int clockColor(Object batteryView) {
        Integer directTint = BATTERY_TINTS.get(batteryView);
        if (directTint != null) return directTint;

        Object target = batteryView;
        if (target instanceof Drawable) {
            target = ((Drawable) target).getCallback();
        }

        View root = target instanceof View ? ((View) target).getRootView() : null;
        TextView best = null;
        for (TextView clock : new java.util.ArrayList<>(CLOCKS)) {
            if (!clock.isAttachedToWindow() || clock.getVisibility() != View.VISIBLE || !clock.isShown()) {
                continue;
            }
            boolean sameRoot = root != null && clock.getRootView() == root;
            if (best == null
                    || (sameRoot && best.getRootView() != root)
                    || (sameRoot == (best.getRootView() == root)
                        && clock.isShown() && !best.isShown())) {
                best = clock;
            }
        }
        if (best != null) {
            return best.getCurrentTextColor();
        }

        int sharedColor = LegacyBatteryView.getClockTextColor();
        return sharedColor;
    }

    private static void applyClockColor(int color) {
        synchronized (PERCENT_VIEWS) {
            for (Map.Entry<Object, TextView> entry : PERCENT_VIEWS.entrySet()) {
                Object owner = entry.getKey();
                TextView percent = entry.getValue();
                if (percent == null) continue;
                percent.setTextColor(color);
                try {
                    ImageView icon = (ImageView) getField(owner, "mBatteryIconView");
                    if (icon != null) {
                        Drawable drawable = icon.getDrawable();
                        if (drawable != null) drawable.invalidateSelf();
                        icon.invalidate();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private interface Action {
        void run() throws Exception;
    }

    private static void safe(Action a) {
        try {
            a.run();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "battery view update failed: " + t);
        }
    }

    private static boolean hasField(Class<?> c, String name) {
        try {
            c.getField(name);
            return true;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    private static Object getField(Object o, String name) throws Exception {
        return o.getClass().getField(name).get(o);
    }

    private static boolean getBool(Object o, String name) throws Exception {
        return o.getClass().getField(name).getBoolean(o);
    }

    private static int getInt(Object o, String name) throws Exception {
        return o.getClass().getField(name).getInt(o);
    }

    private static float getFloat(Object o, String name) throws Exception {
        return o.getClass().getField(name).getFloat(o);
    }
}
