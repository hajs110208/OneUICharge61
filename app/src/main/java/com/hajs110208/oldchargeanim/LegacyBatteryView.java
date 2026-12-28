package com.hajs110208.oldchargeanim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * One UI 6.1 스타일 상태표시줄 배터리: [퍼센트 텍스트] [세로형 아이콘].
 * Compose 로 그려지는 8.5 SamsungBattery 를 AndroidView 로 대체할 때 사용한다.
 */
final class LegacyBatteryView extends LinearLayout {

    private static final int WHITE = 0xFFFFFFFF;
    private static final int DARK = 0xFF141414;

    /** 시계의 실시간 텍스트 색상을 배터리 퍼센티지와 아이콘에 공통 적용한다. */
    private static java.util.ArrayList<?> sAreas;
    private static int sRawTint;
    private static boolean sHaveTint;
    private static volatile int sClockTextColor;
    private static java.lang.reflect.Method sGetTint;
    private static final java.util.Set<LegacyBatteryView> VIEWS =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<LegacyBatteryView, Boolean>());

    /** DarkReceiver.onDarkChanged(areas, darkIntensity, tint) 와 같은 값으로 갱신. */
    static void onDark(java.util.ArrayList<?> areas, int rawTint, ClassLoader cl) {
        try {
            if (sGetTint == null) {
                Class<?> d = cl.loadClass("com.android.systemui.plugins.DarkIconDispatcher");
                sGetTint = d.getMethod("getTint", java.util.Collection.class, View.class, int.class);
            }
        } catch (Throwable t) {
            return;
        }
        sAreas = areas == null ? null : new java.util.ArrayList<Object>(areas);
        sRawTint = rawTint;
        sHaveTint = true;
        for (LegacyBatteryView v : new java.util.ArrayList<>(VIEWS)) {
            v.refresh();
        }
    }

    private static final java.util.Set<TextView> CLOCKS =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<TextView, Boolean>());

    static void setClockTextColor(int color) {
        sClockTextColor = color;
        for (LegacyBatteryView v : new java.util.ArrayList<>(VIEWS)) v.refresh();
    }

    static int getClockTextColor() { return sClockTextColor; }

    static void registerClock(TextView clock) {
        CLOCKS.add(clock);
    }

    /**
     * 상태표시줄 시계의 "지금" 글자색을 매번 직접 읽는다 (캐시된 값 사용 안 함).
     * 같은 창 > 화면에 보임 > 속성상 보임 순으로 가장 알맞은 시계를 고른다. 없으면 0.
     */
    private int clockColor() {
        View root = getRootView();
        TextView best = null;
        int bestScore = -1;
        for (TextView c : new java.util.ArrayList<>(CLOCKS)) {
            // 숨겨진 상태표시줄/퀵패널 시계의 색을 가져오지 않는다.
            if (!c.isAttachedToWindow() || c.getVisibility() != View.VISIBLE || !c.isShown()) {
                continue;
            }
            int score = c.getRootView() == root ? 2 : 1;
            if (score > bestScore) {
                best = c;
                bestScore = score;
            }
        }
        return best == null ? 0 : best.getCurrentTextColor();
    }

    /** 매 프레임 그리기 직전에 시계 색이 바뀌었는지 확인해서 즉시 반영 (실시간 동기화). */
    private final android.view.ViewTreeObserver.OnPreDrawListener preDraw =
            new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    try {
                        if (tint() != lastTint) {
                            refresh();
                        }
                    } catch (Throwable ignored) {
                        // 다음 프레임에 다시 시도
                    }
                    return true;
                }
            };

    // ---- DarkIconDispatcher 직접 구독 (다른 아이콘/시계와 완전히 같은 입력) ----
    private static final java.util.Map<Integer, java.lang.ref.WeakReference<Object>> DISPATCHERS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile ClassLoader sCl;

    static void registerDispatcher(Object dispatcher, int displayId, ClassLoader cl) {
        sCl = cl;
        DISPATCHERS.put(displayId, new java.lang.ref.WeakReference<>(dispatcher));
    }

    private Object receiverProxy;
    private Object attachedDispatcher;
    private java.util.ArrayList<Object> dAreas;
    private int dRaw;
    private boolean dHave;

    private void registerDark() {
        if (attachedDispatcher != null || sCl == null) {
            return;
        }
        try {
            int did = 0;
            try {
                android.view.Display d = getDisplay();
                if (d != null) {
                    did = d.getDisplayId();
                }
            } catch (Throwable ignored) {
                // 기본 디스플레이 사용
            }
            java.lang.ref.WeakReference<Object> ref = DISPATCHERS.get(did);
            Object disp = ref == null ? null : ref.get();
            if (disp == null && !DISPATCHERS.isEmpty()) {
                ref = DISPATCHERS.values().iterator().next();
                disp = ref.get();
            }
            if (disp == null) {
                return;
            }
            if (sGetTint == null) {
                Class<?> d = sCl.loadClass("com.android.systemui.plugins.DarkIconDispatcher");
                sGetTint = d.getMethod("getTint", java.util.Collection.class, View.class, int.class);
            }
            Class<?> rc = sCl.loadClass(
                    "com.android.systemui.plugins.DarkIconDispatcher$DarkReceiver");
            receiverProxy = java.lang.reflect.Proxy.newProxyInstance(sCl, new Class<?>[]{rc},
                    new java.lang.reflect.InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, java.lang.reflect.Method m, Object[] a) {
                            switch (m.getName()) {
                                case "onDarkChanged":
                                    onDarkFromDispatcher((java.util.ArrayList<?>) a[0], (Integer) a[2]);
                                    return null;
                                case "equals":
                                    return proxy == a[0];
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "toString":
                                    return "OldChargeAnimDarkReceiver";
                                default:
                                    return null; // onDarkChangedWithContrast 등
                            }
                        }
                    });
            attachedDispatcher = disp;
            // 등록 즉시 현재 값으로 onDarkChanged 가 호출된다
            disp.getClass().getMethod("addDarkReceiver", rc).invoke(disp, receiverProxy);
        } catch (Throwable t) {
            attachedDispatcher = null;
            receiverProxy = null;
        }
    }

    private void unregisterDark() {
        try {
            if (attachedDispatcher != null && receiverProxy != null) {
                Class<?> rc = sCl.loadClass(
                        "com.android.systemui.plugins.DarkIconDispatcher$DarkReceiver");
                attachedDispatcher.getClass().getMethod("removeDarkReceiver", rc)
                        .invoke(attachedDispatcher, receiverProxy);
            }
        } catch (Throwable ignored) {
            // 이미 해제됨
        }
        attachedDispatcher = null;
        receiverProxy = null;
    }

    private void onDarkFromDispatcher(java.util.ArrayList<?> areas, int raw) {
        dAreas = areas == null ? null : new java.util.ArrayList<Object>(areas);
        dRaw = raw;
        dHave = true;
        refresh();
    }

    // ---- 퀵패널(셰이드 헤더) 처리: 헤더는 자체 색 모델(배터리 테마)을 쓰므로 그 테마를 따른다 ----
    private static final java.util.List<java.lang.ref.WeakReference<Object>> SHADE_EXTS =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private static java.lang.reflect.Field sShadeBatteryField;

    static void registerShadeExt(Object ext) {
        SHADE_EXTS.add(new java.lang.ref.WeakReference<>(ext));
    }

    private boolean inShadeHeader() {
        try {
            for (java.lang.ref.WeakReference<Object> r : SHADE_EXTS) {
                Object ext = r.get();
                if (ext == null) {
                    continue;
                }
                if (sShadeBatteryField == null) {
                    sShadeBatteryField = ext.getClass().getField("batteryComposeView");
                }
                Object host = sShadeBatteryField.get(ext);
                if (host == null) {
                    continue;
                }
                android.view.ViewParent p = getParent();
                while (p != null) {
                    if (p == host) {
                        return true;
                    }
                    p = p.getParent();
                }
            }
        } catch (Throwable ignored) {
            // 상태표시줄 경로 사용
        }
        return false;
    }

    // ---- 터치: Compose AndroidView 가 터치를 삼키므로 상태표시줄(PhoneStatusBarView)로 직접 전달한다 ----
    private View statusBarView;

    private View findStatusBarView() {
        if (statusBarView != null && statusBarView.isAttachedToWindow()) {
            return statusBarView;
        }
        android.view.ViewParent p = getParent();
        while (p != null) {
            if (p instanceof View && p.getClass().getName().endsWith(".PhoneStatusBarView")) {
                statusBarView = (View) p;
                return statusBarView;
            }
            p = p.getParent();
        }
        return null;
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        View bar = findStatusBarView();
        if (bar == null) {
            return false; // 상태표시줄이 아니면(퀵패널 등) 기존 동작
        }
        // 퀵패널을 끌어내리려면 MOVE 까지 모두 필요하므로 모든 이벤트를 전달한다
        try {
            int[] a = new int[2];
            int[] b = new int[2];
            getLocationInWindow(a);
            bar.getLocationInWindow(b);
            android.view.MotionEvent copy = android.view.MotionEvent.obtain(ev);
            copy.offsetLocation(a[0] - b[0], a[1] - b[1]);
            bar.onTouchEvent(copy);
            copy.recycle();
        } catch (Throwable ignored) {
            // 전달 실패 시 무시
        }
        return true;
    }

    private int lastTint;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            try {
                registerDark();
                if (tint() != lastTint) {
                    refresh();
                }
            } catch (Throwable ignored) {
                // 다음 주기에 다시 시도
            }
            postDelayed(this, 250);
        }
    };

    /** 다른 상태표시줄 아이콘과 같은 규칙(DarkIconDispatcher.getTint)으로 이 뷰의 색을 정한다. */
    private int tint() {
        if (inShadeHeader()) {
            // BatteryTheme.Dark = 흰색 아이콘, Light = 어두운 아이콘 (헤더가 자체 계산한 값)
            return lightIcons ? 0xEDFFFFFF : 0xB3000000;
        }
        if (dHave && sGetTint != null) {
            try {
                return (Integer) sGetTint.invoke(null, dAreas, this, dRaw);
            } catch (Throwable ignored) {
                // 아래 대체 경로 사용
            }
        }
        int c = clockColor();
        if (c != 0) {
            return c;
        }
        if (sClockTextColor != 0) {
            return sClockTextColor;
        }
        if (sHaveTint && sGetTint != null) {
            try {
                return (Integer) sGetTint.invoke(null, sAreas, this, sRawTint);
            } catch (Throwable ignored) {
                // 아래 기본값 사용
            }
        }
        return lightIcons ? WHITE : DARK;
    }

    private static boolean isDarkColor(int c) {
        double l = (0.299 * ((c >> 16) & 0xFF) + 0.587 * ((c >> 8) & 0xFF) + 0.114 * (c & 0xFF)) / 255.0;
        return l < 0.5;
    }

    private final TextView percent;
    private final IconView icon;
    private final float density;

    private int level = -1;
    private boolean showPercent = true;
    private boolean plugged;
    private boolean charging;
    private int status = BatteryManager.BATTERY_STATUS_UNKNOWN;
    private boolean lightIcons = true; // true: 흰색 아이콘

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            readIntent(intent);
        }
    };

    private final ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override
        public void onChange(boolean selfChange, Uri uri) {
            readSettings();
            refresh();
        }
    };

    LegacyBatteryView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);

        percent = new TextView(context);
        percent.setSingleLine(true);
        percent.setIncludeFontPadding(false);
        percent.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        float sizePx = 15f * density;
        try {
            int id = context.getResources().getIdentifier(
                    "status_bar_clock_size", "dimen", context.getPackageName());
            if (id != 0) {
                sizePx = context.getResources().getDimensionPixelSize(id);
            }
        } catch (Throwable ignored) {
            // 기본값 사용
        }
        percent.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx);
        applyPercentTypeface(percent);
        LayoutParams tlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMarginEnd(Math.round(2f * density)); // battery_level_margin_end (6.1)
        addView(percent, tlp);

        icon = new IconView(context);
        LayoutParams ilp = new LayoutParams(Math.round(8f * density), Math.round(14f * density));
        ilp.gravity = Gravity.CENTER_VERTICAL;
        addView(icon, ilp);

        VIEWS.add(this);
        readSettings();
        refresh();
    }

    /**
     * 6.1 의 TextAppearance.StatusBar.Clock 과 같은 글꼴(sec, 400)을 직접 지정한다.
     * 지정하지 않으면 테마 글꼴을 따르는데, 알림창 헤더 테마(Theme.SystemUI.QuickSettings.Header)의
     * fontFamily 가 Roboto 계열이라 알림창을 내렸을 때만 글꼴이 달라진다.
     */
    static void applyPercentTypeface(TextView tv) {
        tv.setTypeface(Typeface.create(Typeface.create("sec", Typeface.NORMAL), 400, false));
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyPercentTypeface(percent); // 시스템 글꼴 변경 반영
    }

    void setLightIcons(boolean light) {
        if (lightIcons != light) {
            lightIcons = light;
            refresh();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        removeCallbacks(poll);
        postDelayed(poll, 250);
        registerDark();
        try {
            getViewTreeObserver().addOnPreDrawListener(preDraw);
        } catch (Throwable ignored) {
            // 폴링으로 대체
        }
        try {
            Intent sticky = getContext().registerReceiver(receiver,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (sticky != null) {
                readIntent(sticky);
            }
            BatterySettings.observe(getContext(), observer);
        } catch (Throwable ignored) {
            // 값이 갱신되지 않을 뿐 SystemUI 에는 영향 없음
        }
        readSettings();
        refresh();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(poll);
        unregisterDark();
        dHave = false;
        try {
            getViewTreeObserver().removeOnPreDrawListener(preDraw);
        } catch (Throwable ignored) {
            // 이미 해제됨
        }
        try {
            getContext().unregisterReceiver(receiver);
        } catch (Throwable ignored) {
            // 이미 해제됨
        }
        try {
            getContext().getContentResolver().unregisterContentObserver(observer);
        } catch (Throwable ignored) {
            // 이미 해제됨
        }
    }

    private void readIntent(Intent i) {
        int lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        level = (lv < 0 || scale <= 0) ? -1 : Math.round(lv * 100f / scale);
        plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        status = i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        charging = plugged && (status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL);
        refresh();
    }

    /** 설정 / Good Lock 의 표시 설정을 반영한다. 읽지 못하면 모두 표시. */
    private void readSettings() {
        boolean hidden = false;
        boolean showIcon = true;
        showPercent = true;
        try {
            Context c = getContext();
            hidden = BatterySettings.isHidden(c);
            showIcon = BatterySettings.showIcon(c);
            showPercent = BatterySettings.showPercent(c);
        } catch (Throwable ignored) {
            // 기본값(모두 표시) 사용
        }
        // GONE 이면 AndroidViewHolder 도 0 크기로 측정되어 빈 자리가 남지 않는다
        setVisibility(hidden ? View.GONE : View.VISIBLE);
        icon.setVisibility(showIcon ? View.VISIBLE : View.GONE);
    }

    private void refresh() {
        lastTint = tint();
        percent.setTextColor(lastTint);
        boolean show = showPercent && level >= 0;
        percent.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            percent.setText(level + "%");
        }
        icon.invalidate();
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (changed) {
            // 위치가 정해지면 영역(areas) 판정이 달라질 수 있음
            percent.setTextColor(tint());
            icon.invalidate();
        }
    }

    private final class IconView extends View {
        IconView(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            try {
                int w = getWidth();
                int h = getHeight();
                int tint = tint();
                LegacyBatteryRenderer.drawState(canvas, w, h, level, plugged, charging, status,
                        1, false, isDarkColor(tint) ? 1f : 0f, tint, tint,
                        0xFFE53935, getContext());
            } catch (Throwable ignored) {
                // 그리기 실패 시 아무것도 그리지 않음
            }
        }
    }
}
