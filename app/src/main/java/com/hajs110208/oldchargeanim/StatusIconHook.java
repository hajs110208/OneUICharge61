package com.hajs110208.oldchargeanim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 상태표시줄 시스템 아이콘을 One UI 6.1 처럼 되돌린다.
 *
 * 1) 절전 모드 아이콘
 *    6.1 은 PhoneStatusBarPolicy 가 절전 슬롯에 stat_sys_power_saver 를 넣고 절전 상태에 따라 켜고 껐다.
 *    새 버전은 이 코드를 없애고 배터리 아이콘 안에 표시하지만, 드로어블은 그대로 남아 있으므로
 *    같은 StatusBarIconControllerImpl 에 아이콘을 다시 등록한다.
 *
 * 2) VoLTE / 블루투스 연결됨 / 알람 아이콘
 *    StatusBarIconControllerImpl.hideBySimplification() 이 HOME/KEYGUARD 위치에서 허용 목록에 없는 슬롯을
 *    숨긴다. (알림창을 내리면 위치가 달라 보인다) ims_volte*, 블루투스 연결됨, 알람, 절전 슬롯은
 *    숨기지 않게 한다. (연결 없이 켜져만 있는 블루투스 아이콘은 별도 슬롯이라 원래대로 숨겨진다)
 *    듀얼심 통합 신호 아이콘일 때의 hideByStackedMobileIcon() 은 그대로 둔다.
 */
final class StatusIconHook {

    private static final String TAG = "[OldChargeAnim] ";
    private static final String CONTROLLER =
            "com.android.systemui.statusbar.phone.ui.StatusBarIconControllerImpl";
    private static final String POLICY =
            "com.android.systemui.statusbar.phone.PhoneStatusBarPolicy";
    private static final String VOLTE_SLOT_PREFIX = "ims_volte";
    private static final String DEFAULT_POWER_SLOT = "power_saver";
    private static final String SETTING_EMERGENCY_MODE = "emergency_mode";

    /** 절전 아이콘이 들어간 슬롯 이름. 등록 전에는 null. */
    private static volatile String sPowerSlot;

    /** 블루투스 연결됨 아이콘의 슬롯 이름. PhoneStatusBarPolicy 가 생성되면 채워진다. */
    private static volatile String sBluetoothSlot;
    /** 알람 아이콘의 슬롯 이름. 위와 같이 채워진다. */
    private static volatile String sAlarmSlot;

    private StatusIconHook() {}

    static void install(ClassLoader cl) {
        try {
            Class<?> controller = cl.loadClass(CONTROLLER);

            XposedBridge.hookAllMethods(controller, "hideBySimplification", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // (IconManager, String slot)
                    Object[] a = param.args;
                    if (a != null && a.length == 2 && a[1] instanceof String
                            && isAlwaysAllowed((String) a[1])) {
                        param.setResult(Boolean.FALSE);
                    }
                }
            });

            XposedBridge.hookAllConstructors(controller, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    final Object instance = param.thisObject;
                    // 아이콘 뷰를 만들기 때문에 메인 스레드에서, 생성이 끝난 뒤 등록한다
                    new Handler(Looper.getMainLooper()).post(() -> {
                        try {
                            new PowerSaveIcon(instance).start();
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "power save icon failed: " + t);
                        }
                    });
                }
            });
            XposedBridge.log(TAG + "status icons hooked (power save, VoLTE)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "status icon hook failed: " + t);
        }

        // 슬롯 이름은 프레임워크 문자열이므로 정책 객체가 읽어 둔 값을 쓴다.
        // 아이콘 등록(init)은 생성자 뒤에 실행되어 첫 등록부터 적용된다.
        try {
            XposedBridge.hookAllConstructors(cl.loadClass(POLICY), new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        sBluetoothSlot = (String) field(param.thisObject, "mSlotBluetoothConnected");
                        XposedBridge.log(TAG + "bluetooth connected slot: " + sBluetoothSlot);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "bluetooth slot lookup failed: " + t);
                    }
                    try {
                        sAlarmSlot = (String) field(param.thisObject, "mSlotAlarmClock");
                        XposedBridge.log(TAG + "alarm slot: " + sAlarmSlot);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "alarm slot lookup failed: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "bluetooth/alarm icon hook failed: " + t);
        }
    }

    private static boolean isAlwaysAllowed(String slot) {
        return slot.startsWith(VOLTE_SLOT_PREFIX) || slot.equals(sPowerSlot)
                || slot.equals(sBluetoothSlot)
                || slot.equals(sAlarmSlot);
    }

    /** 절전 상태에 맞춰 아이콘을 켜고 끈다. (6.1 과 같이 긴급 모드에서는 숨김) */
    private static final class PowerSaveIcon {
        private final Object controller;
        private final Context context;
        private final PowerManager power;
        private final Method setIconVisibility;
        private String slot;

        PowerSaveIcon(Object controller) throws Exception {
            this.controller = controller;
            context = (Context) field(controller, "mContext");
            power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            setIconVisibility = controller.getClass()
                    .getMethod("setIconVisibility", String.class, boolean.class);
        }

        void start() throws Exception {
            Resources res = context.getResources();
            String pkg = context.getPackageName();
            int icon = res.getIdentifier("stat_sys_power_saver", "drawable", pkg);
            if (icon == 0) {
                XposedBridge.log(TAG + "stat_sys_power_saver not found");
                return;
            }
            int label = res.getIdentifier("battery_detail_switch_title", "string", pkg);

            slot = findPowerSlot();
            sPowerSlot = slot;
            controller.getClass()
                    .getMethod("setIcon", CharSequence.class, String.class, int.class)
                    .invoke(controller, label != 0 ? res.getText(label) : null, slot, icon);
            update();

            context.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    update();
                }
            }, new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));
            context.getContentResolver().registerContentObserver(
                    Settings.System.getUriFor(SETTING_EMERGENCY_MODE), false,
                    new ContentObserver(new Handler(Looper.getMainLooper())) {
                        @Override
                        public void onChange(boolean selfChange) {
                            update();
                        }
                    });
        }

        /**
         * 프레임워크의 슬롯 목록(config_statusBarIcons)에 절전 슬롯이 남아 있으면 그 자리를 쓴다.
         * 없으면 새 이름을 쓰고, 이때 컨트롤러가 맨 왼쪽에 슬롯을 만든다.
         */
        private String findPowerSlot() {
            try {
                Object list = field(controller, "mStatusBarIconList");
                for (Object s : (List<?>) field(list, "mSlots")) {
                    String name = (String) field(s, "mName");
                    if (name.contains("power_sav") || name.contains("powersav")) {
                        return name;
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + "power save slot lookup failed: " + t);
            }
            return DEFAULT_POWER_SLOT;
        }

        private void update() {
            try {
                boolean emergency = Settings.System.getInt(
                        context.getContentResolver(), SETTING_EMERGENCY_MODE, 0) == 1;
                setIconVisibility.invoke(controller, slot, power.isPowerSaveMode() && !emergency);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "power save icon update failed: " + t);
            }
        }
    }

    private static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getField(name);
        return f.get(o);
    }
}
