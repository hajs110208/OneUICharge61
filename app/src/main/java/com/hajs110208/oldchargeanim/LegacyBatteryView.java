package com.hajs110208.oldchargeanim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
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

    private static final String SETTING_SHOW_PERCENT = "status_bar_show_battery_percent";
    private static final int WHITE = 0xFFFFFFFF;
    private static final int DARK = 0xFF141414;

    /** 상태표시줄 시계의 현재 틴트 (DarkIconDispatcher 결과). 0 이면 아직 모름. */
    private static int sTint;
    private static final java.util.Set<LegacyBatteryView> VIEWS =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<LegacyBatteryView, Boolean>());

    /** 시계 색이 바뀔 때 호출: 모든 배터리 뷰를 같은 색으로 갱신. */
    static void onTint(int tint) {
        sTint = tint;
        for (LegacyBatteryView v : new java.util.ArrayList<>(VIEWS)) {
            v.refresh();
        }
    }

    private int tint() {
        return sTint != 0 ? sTint : (lightIcons ? WHITE : DARK);
    }

    private static boolean isDarkColor(int c) {
        double l = (0.299 * ((c >> 16) & 0xFF) + 0.587 * ((c >> 8) & 0xFF) + 0.114 * (c & 0xFF)) / 255.0;
        return l < 0.5;
    }

    private final TextView percent;
    private final IconView icon;
    private final float density;

    private int level = -1;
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
        LayoutParams tlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMarginEnd(Math.round(2f * density)); // battery_level_margin_end (6.1)
        addView(percent, tlp);

        icon = new IconView(context);
        LayoutParams ilp = new LayoutParams(Math.round(8f * density), Math.round(14f * density));
        ilp.gravity = Gravity.CENTER_VERTICAL;
        addView(icon, ilp);

        VIEWS.add(this);
        refresh();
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
        try {
            Intent sticky = getContext().registerReceiver(receiver,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (sticky != null) {
                readIntent(sticky);
            }
            getContext().getContentResolver().registerContentObserver(
                    Settings.System.getUriFor(SETTING_SHOW_PERCENT), false, observer);
        } catch (Throwable ignored) {
            // 값이 갱신되지 않을 뿐 SystemUI 에는 영향 없음
        }
        refresh();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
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

    private boolean showPercent() {
        try {
            return Settings.System.getInt(getContext().getContentResolver(),
                    SETTING_SHOW_PERCENT, 1) != 0;
        } catch (Throwable t) {
            return true;
        }
    }

    private void refresh() {
        percent.setTextColor(tint());
        boolean show = showPercent() && level >= 0;
        percent.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            percent.setText(level + "%");
        }
        icon.invalidate();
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
