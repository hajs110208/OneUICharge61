package com.hajs110208.oldchargeanim;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.media.MediaPlayer;
import android.media.SoundPool;
import android.net.Uri;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * /system/media/audio/ui 의 시스템 사운드를 모듈에 들어 있는 One UI 6.1 파일로 바꿔 재생한다.
 *
 * 재생하는 쪽(SystemUI, 시스템 프레임워크, 카메라 등)이 모두 SoundPool.load(경로) 또는
 * MediaPlayer.setDataSource(경로/Uri) 로 파일을 열기 때문에, 이 두 곳에서 파일만 바꾼다.
 * LSPosed 범위에 들어 있는 앱에서만 동작하며, 실패하면 원래 파일이 그대로 재생된다.
 */
final class SoundHook {

    private static final String TAG = "[OldChargeAnim] ";
    private static final String UI_SOUND_DIR = "media/audio/ui/";
    private static final String EXT = ".ogg";

    /** assets/sounds 에 들어 있는 파일 (확장자 제외). */
    private static final String[] SOUNDS = {
            "ChargingStarted", "ChargingStarted_Fast", "LowBattery", "Lock", "Unlock",
            "Screen_Capture", "TW_Volume_control", "TW_Silent_mode_off", "camera_click",
    };
    /** 설정의 시스템 사운드 테마. 파일 이름 뒤에 붙는다. (예: Lock_Calm.ogg) */
    private static final String[] THEMES = {"", "_Calm", "_Fun", "_Retro"};

    private static String sModulePath;
    private static AssetManager sAssets;
    private static boolean sInstalled;

    private SoundHook() {}

    static void setModulePath(String path) {
        sModulePath = path;
    }

    static synchronized void install(String packageName) {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        try {
            XposedBridge.hookAllMethods(SoundPool.class, "load", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // load(String path, int priority)
                    Object[] a = param.args;
                    if (a == null || a.length != 2 || !(a[0] instanceof String)) {
                        return;
                    }
                    try (AssetFileDescriptor fd = replacement((String) a[0])) {
                        if (fd == null) {
                            return;
                        }
                        int id = ((SoundPool) param.thisObject).load(fd, (Integer) a[1]);
                        if (id != 0) {
                            param.setResult(id);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "sound replace failed: " + t);
                    }
                }
            });
            XposedBridge.hookAllMethods(MediaPlayer.class, "setDataSource", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // setDataSource(String, ...) 또는 setDataSource(Context, Uri, ...)
                    Object[] a = param.args;
                    String path = null;
                    if (a != null && a.length > 0 && a[0] instanceof String) {
                        path = (String) a[0];
                    } else if (a != null && a.length > 1 && a[1] instanceof Uri) {
                        path = a[1].toString();
                    }
                    try (AssetFileDescriptor fd = replacement(path)) {
                        if (fd == null) {
                            return;
                        }
                        ((MediaPlayer) param.thisObject).setDataSource(
                                fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
                        param.setResult(null);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "sound replace failed: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + "sounds hooked in " + packageName);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "sound hook failed: " + t);
        }
    }

    /** 바꿀 소리이고 설정이 켜져 있으면 6.1 파일을, 아니면 null 을 돌려준다. */
    private static AssetFileDescriptor replacement(String path) throws Exception {
        String name = match(path);
        if (name == null || !ModuleOptions.read(ModulePrefs.LEGACY_SOUNDS)) {
            return null;
        }
        return assets().openFd("sounds/" + name + EXT);
    }

    static String match(String path) {
        if (path == null || !path.endsWith(EXT) || !path.contains(UI_SOUND_DIR)) {
            return null;
        }
        String base = path.substring(path.lastIndexOf('/') + 1, path.length() - EXT.length());
        for (String sound : SOUNDS) {
            for (String theme : THEMES) {
                if (base.equals(sound + theme)) {
                    return sound;
                }
            }
        }
        return null;
    }

    /** 후킹된 앱에는 모듈 패키지가 보이지 않을 수 있어, APK 경로로 직접 연다. */
    private static synchronized AssetManager assets() throws Exception {
        if (sAssets == null) {
            AssetManager am = AssetManager.class.getDeclaredConstructor().newInstance();
            Object cookie = AssetManager.class.getMethod("addAssetPath", String.class)
                    .invoke(am, sModulePath);
            if (Integer.valueOf(0).equals(cookie)) {
                throw new IllegalStateException("cannot open " + sModulePath);
            }
            sAssets = am;
        }
        return sAssets;
    }
}
