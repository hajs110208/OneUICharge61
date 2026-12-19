package com.hajs110208.oldchargeanim;

import android.animation.ArgbEvaluator;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

import java.lang.reflect.Field;

/**
 * One UI 6.1 (SystemUI 14)의 LegacySamsungBatteryMeterDrawable.draw() 를 재현한 렌더러.
 *
 * 6.1 아이콘은 8x14 (viewport) 세로형 배터리이다.
 *   - 위쪽 캡/어깨 (stat_sys_battery_over_95), 아래쪽 둥근 바닥 (stat_sys_battery_under_15) 은 벡터 도형
 *   - 가운데 몸통(y = 3.867 ~ 11)은 "배경 막대 + 레벨 채움 막대"를 직접 그린다
 *   - 충전 중이면 번개를 그라데이션으로 그린다 (채움 영역은 어두운색, 나머지는 밝은색)
 *   - 4% 이하 + 미충전이면 경고 기호, 배터리 정보가 없으면 "X"
 *
 * 8.5 SamsungBatteryMeterDrawable 의 public 필드(batteryState, iconTint, batteryLevelColor,
 * darkIntensity, context)를 리플렉션으로 읽어서 사용한다.
 */
final class LegacyBatteryRenderer {

    private static final float VIEWPORT_W = 8f;
    private static final float VIEWPORT_H = 14f;
    private static final float BODY_TOP = 3.867f;   // over_95 도형의 아래 끝
    private static final float BODY_BOTTOM = 11f;   // under_15 도형의 위 끝

    private static final int CRITICAL_LEVEL = 4;
    private static final int COLOR_LEVEL_THRESHOLD = 15;
    private static final int FULL_FRAME_LEVEL = 96;
    private static final int FRAME_ALPHA_DIM = 89;  // 0.35

    private static final int BG_LIGHT = 0x59FFFFFF;
    private static final int BG_DARK = 0x59000000;
    private static final int BOLT_LIGHT = 0xFFFFFFFF;
    private static final int BOLT_DARK = 0xFF141414;
    private static final int INVALID_TEXT_COLOR = -1559543;
    private static final int FALLBACK_ERROR_COLOR = 0xFFE53935;

    private static final ArgbEvaluator EVAL = new ArgbEvaluator();

    // ---- 리플렉션 캐시 ----
    private static boolean sInit;
    private static Field fState, fDark, fTint, fLevelColor, fContext;
    private static Field sLevel, sPlugged, sCharging, sStatus, sOnline, sDirect;

    // ---- 도형 (viewport 좌표) ----
    private static final Path TOP = new Path();
    private static final Path BOTTOM = new Path();
    private static final Path BOLT = new Path();

    static {
        // stat_sys_battery_over_95
        TOP.moveTo(5.828f, 2.567f);
        TOP.lineTo(5.828f, 1.591f);
        TOP.cubicTo(5.828f, 1.26f, 5.56f, 0.991f, 5.228f, 0.991f);
        TOP.lineTo(2.7667f, 0.991f);
        TOP.cubicTo(2.4347f, 0.991f, 2.1667f, 1.26f, 2.1667f, 1.591f);
        TOP.lineTo(2.1667f, 2.567f);
        TOP.lineTo(1.3f, 2.567f);
        TOP.cubicTo(0.5827f, 2.567f, 0f, 3.149f, 0f, 3.867f);
        TOP.lineTo(8f, 3.867f);
        TOP.cubicTo(8f, 3.149f, 7.4173f, 2.567f, 6.7f, 2.567f);
        TOP.lineTo(5.828f, 2.567f);
        TOP.close();

        // stat_sys_battery_under_15
        BOTTOM.moveTo(0f, 11f);
        BOTTOM.lineTo(0f, 11.709f);
        BOTTOM.cubicTo(0f, 12.427f, 0.582f, 13.009f, 1.3f, 13.009f);
        BOTTOM.lineTo(6.7f, 13.009f);
        BOTTOM.cubicTo(7.418f, 13.009f, 8f, 12.427f, 8f, 11.709f);
        BOTTOM.lineTo(8f, 11f);
        BOTTOM.lineTo(0f, 11f);
        BOTTOM.close();

        // 6.1 stat_sys_battery_charging (번개, 8x14)
        BOLT.moveTo(6.146f, 7.266f);
        BOLT.lineTo(3.074f, 10.886f);
        BOLT.cubicTo(2.818f, 11.114f, 2.569f, 10.892f, 2.64f, 10.704f);
        BOLT.lineTo(3.829f, 8.095f);
        BOLT.cubicTo(3.851f, 8.035f, 3.807f, 7.972f, 3.744f, 7.972f);
        BOLT.lineTo(2.263f, 7.972f);
        BOLT.cubicTo(1.995f, 7.972f, 1.818f, 7.692f, 1.934f, 7.45f);
        BOLT.lineTo(3.17f, 4.855f);
        BOLT.cubicTo(3.23f, 4.728f, 3.359f, 4.647f, 3.499f, 4.647f);
        BOLT.lineTo(4.688f, 4.647f);
        BOLT.cubicTo(4.963f, 4.647f, 5.139f, 4.939f, 5.011f, 5.182f);
        BOLT.lineTo(4.302f, 6.523f);
        BOLT.cubicTo(4.269f, 6.583f, 4.313f, 6.657f, 4.382f, 6.657f);
        BOLT.lineTo(5.875f, 6.657f);
        BOLT.cubicTo(6.191f, 6.657f, 6.357f, 7.031f, 6.146f, 7.266f);
        BOLT.close();
    }

    private LegacyBatteryRenderer() {}

    /** 6.1 기준 아이콘 크기(dp). 6.1 의 status_bar_battery_icon_width/height. */
    static int intrinsicWidthPx(float density) { return Math.round(7.8f * density); }

    static int intrinsicHeightPx(float density) { return Math.round(13f * density); }

    /** 6.1 상태표시줄에서 아이콘 View 크기(dp). samsung_status_bar_battery_icon_width/height. */
    static int viewWidthPx(float density, float ratio) { return Math.round(8f * density * ratio); }

    static int viewHeightPx(float density, float ratio) { return Math.round(14f * density * ratio); }

    private static synchronized boolean init(Object drawable) throws Exception {
        if (sInit) {
            return fState != null;
        }
        Class<?> c = drawable.getClass();
        fState = c.getField("batteryState");
        fDark = c.getField("darkIntensity");
        fTint = c.getField("iconTint");
        fLevelColor = c.getField("batteryLevelColor");
        fContext = c.getField("context");
        Class<?> s = fState.getType();
        sLevel = s.getField("level");
        sPlugged = s.getField("pluggedIn");
        sCharging = s.getField("charging");
        sStatus = s.getField("batteryStatus");
        sOnline = s.getField("batteryOnline");
        sDirect = s.getField("isDirectPowerMode");
        sInit = true;
        return true;
    }

    /** @return true 면 그렸음(원래 draw 생략), false 면 원래 draw 실행 */
    static boolean draw(Object drawableObj, Canvas canvas) {
        return draw(drawableObj, canvas, 0);
    }

    static boolean draw(Object drawableObj, Canvas canvas, int clockColor) {
        try {
            if (!init(drawableObj)) {
                return false;
            }
            Drawable d = (Drawable) drawableObj;
            Object st = fState.get(drawableObj);
            if (st == null) {
                return false;
            }
            Rect bounds = d.getBounds();
            int w = bounds.width();
            int h = bounds.height();
            if (w <= 0 || h <= 0) {
                return false;
            }
            Context ctx = (Context) fContext.get(drawableObj);

            boolean direct = sDirect.getBoolean(st);
            boolean plugged = sPlugged.getBoolean(st);
            boolean charging = sCharging.getBoolean(st);
            int status = sStatus.getInt(st);
            int online = sOnline.getInt(st);
            int rawLevel = sLevel.getInt(st);

            int level;
            if (direct) {
                level = 100;
            } else if (online == 0) {
                level = 0;
            } else {
                level = rawLevel;
            }
            if (level == -1) {
                return true; // 아직 정보 없음: 아무것도 그리지 않음 (6.1 과 동일)
            }

            float dark = clamp01(fDark.getFloat(drawableObj));
            int frameColor = clockColor != 0 ? clockColor : fTint.getInt(drawableObj);
            int levelColor = clockColor != 0 ? clockColor : fLevelColor.getInt(drawableObj);
            drawState(canvas, w, h, level, plugged, charging, status, online, direct, dark,
                    frameColor, levelColor, errorColor(ctx), ctx);
            return true;
        } catch (Throwable t) {
            // 문제가 생기면 원래 draw 로 폴백
            return false;
        }
    }

    /** 상태값만으로 6.1 아이콘을 그린다. (level == -1 이면 아무것도 그리지 않음) */
    static void drawState(Canvas canvas, int w, int h, int level, boolean plugged,
                          boolean charging, int status, int online, boolean direct, float dark,
                          int frameColor, int levelColor, int errorColor, Context ctx) {
        if (level == -1) {
            return;
        }
        {
            float sx = w / VIEWPORT_W;
            float sy = h / VIEWPORT_H;
            Matrix m = new Matrix();
            m.setScale(sx, sy);

            // 몸통 영역 (프레임 1px 겹침)
            int bodyLeft = 0;
            int bodyRight = w;
            // 프레임/몸통 경계를 정수 픽셀에 맞춰서(클립으로 정확히 분할) 반투명 영역이 겹치거나 틈이 생기지 않게 한다
            int bodyTop = (int) Math.floor(BODY_TOP * sy);
            int bodyBottom = (int) Math.ceil(BODY_BOTTOM * sy);
            int bodyH = bodyBottom - bodyTop;

            // 1) 프레임 (위: 캡, 아래: 바닥)
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            Path top = new Path(TOP);
            top.transform(m);
            p.setColor(frameColor);
            if (level < FULL_FRAME_LEVEL) {
                p.setAlpha(FRAME_ALPHA_DIM);
            } // 그 외에는 색 자체의 알파를 유지 (레벨 막대와 같은 농도)
            canvas.save();
            canvas.clipRect(0, 0, w, bodyTop);
            canvas.drawPath(top, p);
            canvas.restore();

            Path bottom = new Path(BOTTOM);
            bottom.transform(m);
            p.setColor(level > CRITICAL_LEVEL
                    ? colorForLevel(level, plugged, charging, levelColor, errorColor) : frameColor);
            if (level <= CRITICAL_LEVEL) {
                p.setAlpha(FRAME_ALPHA_DIM);
            } // 그 외에는 색 자체의 알파를 유지 (레벨 막대와 같은 농도: 아래만 더 진해지는 문제 방지)
            canvas.save();
            canvas.clipRect(0, bodyBottom, w, h);
            canvas.drawPath(bottom, p);
            canvas.restore();

            // 2) 레벨 막대
            float frac;
            if (level >= FULL_FRAME_LEVEL) {
                frac = 1f;
            } else if (level <= COLOR_LEVEL_THRESHOLD) {
                frac = 0f;
            } else {
                frac = (level - COLOR_LEVEL_THRESHOLD) / 85f;
            }
            int fillH = (int) (bodyH * frac);
            int fillTop = bodyBottom - fillH;

            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor((Integer) EVAL.evaluate(dark, BG_LIGHT, BG_DARK));
            // 프레임(반투명)과 겹치는 1px 에서 알파가 두 번 합성되어 검은 줄이 생기므로, 프레임 영역은 제외하고 그린다
            canvas.drawRect(bodyLeft, bodyTop, bodyRight, fillTop, bg);

            Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            fill.setColor(colorForLevel(level, plugged, charging, levelColor, errorColor));
            canvas.drawRect(bodyLeft, fillTop, bodyRight, bodyBottom, fill);

            // 3) 번개 / 경고 / X
            if (online == 0) {
                Paint tp = textPaint(INVALID_TEXT_COLOR, h);
                float textH = -tp.getFontMetrics().ascent;
                canvas.drawText("X", w * 0.5f, (h + textH) * 0.43f, tp);
            } else if (showBolt(direct, plugged, status)) {
                int boltLight = (Integer) EVAL.evaluate(dark, BOLT_LIGHT, BOLT_DARK);
                int boltDark = (Integer) EVAL.evaluate(dark, BOLT_DARK, BOLT_LIGHT);
                int c01 = level <= CRITICAL_LEVEL ? boltLight : boltDark;
                float a = bodyH > 0 ? fillH / (float) bodyH : 0f;
                LinearGradient g = new LinearGradient(0f, bodyBottom, 0f, bodyTop,
                        new int[]{c01, c01, boltLight, boltLight},
                        new float[]{0f, a, a, 1f}, Shader.TileMode.CLAMP);
                Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
                bp.setShader(g);
                Path bolt = new Path(BOLT);
                bolt.transform(m);
                canvas.drawPath(bolt, bp);
            } else if (!plugged && level <= CRITICAL_LEVEL) {
                // 경고 기호는 몸통(채움 영역) 정중앙에 실제 글자 경계 기준으로 맞춘다
                Paint tp = textPaint(errorColor, h);
                tp.setTextSize(0.95f * bodyH);
                String sym = warningSymbol(ctx);
                android.graphics.Rect tb = new android.graphics.Rect();
                tp.getTextBounds(sym, 0, sym.length(), tb);
                float cx = w * 0.5f - tb.exactCenterX();
                float cy = (bodyTop + bodyBottom) * 0.5f - tb.exactCenterY();
                canvas.drawText(sym, cx, cy, tp);
            }
        }
    }

    private static boolean showBolt(boolean direct, boolean plugged, int status) {
        if (direct) {
            return true;
        }
        return plugged && status != 5 && status != 3 && status != 4;
    }

    private static int colorForLevel(int level, boolean plugged, boolean charging,
                                     int levelColor, int errorColor) {
        if (plugged && charging) {
            return levelColor;
        }
        if (level <= COLOR_LEVEL_THRESHOLD) {
            return errorColor;
        }
        return levelColor;
    }

    private static Paint textPaint(int color, int h) {
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(color);
        tp.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTextSize(0.666f * h); // battery_meter_text_size_ratio * height
        return tp;
    }

    private static String warningSymbol(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier(
                    "battery_meter_very_low_overlay_symbol", "string", ctx.getPackageName());
            if (id != 0) {
                return ctx.getString(id);
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return "!";
    }

    private static int errorColor(Context ctx) {
        try {
            TypedArray ta = ctx.obtainStyledAttributes(new int[]{android.R.attr.colorError});
            try {
                return ta.getColor(0, FALLBACK_ERROR_COLOR);
            } finally {
                ta.recycle();
            }
        } catch (Throwable t) {
            return FALLBACK_ERROR_COLOR;
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}
