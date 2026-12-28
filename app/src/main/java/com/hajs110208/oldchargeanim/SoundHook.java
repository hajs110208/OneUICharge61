package com.hajs110208.oldchargeanim;

import android.media.MediaPlayer;
import android.media.SoundPool;
import android.net.Uri;

import java.io.FileNotFoundException;
import java.io.RandomAccessFile;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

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
    /** 이미 로그를 남긴 소리. (같은 줄이 계속 쌓이지 않게 한다) */
    private static final Set<String> LOGGED = new HashSet<>();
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
                    String path = (String) a[0];
                    try (ApkSound sound = replacement(path)) {
                        if (sound == null) {
                            return;
                        }
                        int id = ((SoundPool) param.thisObject).load(sound.file.getFD(),
                                sound.offset, sound.length, (Integer) a[1]);
                        logOnce(path, id != 0 ? "replaced (SoundPool)" : "SoundPool refused the file");
                        if (id != 0) {
                            param.setResult(id);
                        }
                    } catch (Throwable t) {
                        logOnce(path, "failed: " + t);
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
                    try (ApkSound sound = replacement(path)) {
                        if (sound == null) {
                            return;
                        }
                        ((MediaPlayer) param.thisObject).setDataSource(
                                sound.file.getFD(), sound.offset, sound.length);
                        logOnce(path, "replaced (MediaPlayer)");
                        param.setResult(null);
                    } catch (Throwable t) {
                        logOnce(path, "failed: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + "sounds hooked in " + packageName + ", enabled="
                    + ModuleOptions.read(ModulePrefs.LEGACY_SOUNDS));
        } catch (Throwable t) {
            XposedBridge.log(TAG + "sound hook failed: " + t);
        }
    }

    /**
     * 미리 컴파일된 SystemUI 에는 load()/setDataSource() 가 호출한 쪽에 합쳐져(인라인) 후킹을 지나치는
     * 경우가 있을 수 있다. 소리를 여는 메서드의 최적화를 풀어 항상 후킹을 거치게 한다.
     */
    static void deoptimizeCallers(ClassLoader cl) {
        String[][] callers = {
                {"com.android.systemui.keyguard.KeyguardViewMediator", "setupLocked"},
                {"com.android.systemui.keyguard.SafeUIKeyguardViewMediator", "setupLocked"},
                {"com.android.systemui.volume.util.SoundPoolWrapper$makeSound$1", "run"},
                {"com.android.systemui.screenshot.sep.ScreenshotCaptureSound", "play"},
                {"com.android.systemui.media.NotificationPlayer$CreationAndCompletionThread", "run"},
        };
        Method deoptimize;
        try {
            deoptimize = XposedBridge.class.getMethod("deoptimizeMethod", Member.class);
        } catch (Throwable t) {
            return; // 이 기능이 없는 Xposed 버전
        }
        for (String[] c : callers) {
            try {
                for (Method m : cl.loadClass(c[0]).getDeclaredMethods()) {
                    // 난독화 과정에서 setupLocked$1 처럼 번호가 붙기도 한다
                    if (m.getName().equals(c[1]) || m.getName().startsWith(c[1] + "$")) {
                        deoptimize.invoke(null, m);
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + "deoptimize failed (" + c[0] + "): " + t);
            }
        }
    }

    /** 바꿀 소리이고 설정이 켜져 있으면 6.1 파일을, 아니면 null 을 돌려준다. */
    private static ApkSound replacement(String path) throws Exception {
        String name = match(path);
        if (name == null) {
            return null;
        }
        if (!ModuleOptions.read(ModulePrefs.LEGACY_SOUNDS)) {
            logOnce(path, "option is off");
            return null;
        }
        return ApkSound.open(sModulePath, "assets/sounds/" + name + EXT);
    }

    private static void logOnce(String path, String result) {
        String line = "sound " + path + ": " + result;
        synchronized (LOGGED) {
            if (!LOGGED.add(line)) {
                return;
            }
        }
        XposedBridge.log(TAG + line);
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

    /**
     * 모듈 APK 안에 압축하지 않고 들어 있는 소리의 위치.
     * 후킹된 앱에는 모듈 패키지가 보이지 않을 수 있고 AssetManager 로 경로를 여는 것은 비공개 API 이므로,
     * ZIP 목차를 직접 읽어 SoundPool / MediaPlayer 에 넘길 오프셋을 구한다.
     */
    static final class ApkSound implements AutoCloseable {
        private static final int END_SIGNATURE = 0x06054b50;
        private static final int ENTRY_SIGNATURE = 0x02014b50;

        final RandomAccessFile file;
        final long offset;
        final long length;

        private ApkSound(RandomAccessFile file, long offset, long length) {
            this.file = file;
            this.offset = offset;
            this.length = length;
        }

        static ApkSound open(String apk, String entry) throws Exception {
            if (apk == null) {
                throw new IllegalStateException("module path is unknown");
            }
            RandomAccessFile f = new RandomAccessFile(apk, "r");
            try {
                return find(f, entry);
            } catch (Throwable t) {
                f.close();
                throw t;
            }
        }

        private static ApkSound find(RandomAccessFile f, String entry) throws Exception {
            long end = f.length() - 22;
            long min = Math.max(0, end - 0xFFFF);
            while (end >= min && int32(f, end) != END_SIGNATURE) {
                end--;
            }
            if (end < min) {
                throw new IllegalStateException("not a zip file");
            }
            int count = int16(f, end + 10);
            long pos = int32(f, end + 16) & 0xFFFFFFFFL;
            for (int i = 0; i < count && int32(f, pos) == ENTRY_SIGNATURE; i++) {
                int nameLength = int16(f, pos + 28);
                if (nameLength == entry.length()) {
                    byte[] name = new byte[nameLength];
                    f.seek(pos + 46);
                    f.readFully(name);
                    if (entry.equals(new String(name, "UTF-8"))) {
                        if (int16(f, pos + 10) != 0) {
                            throw new IllegalStateException(entry + " is compressed");
                        }
                        long length = int32(f, pos + 24) & 0xFFFFFFFFL;
                        long local = int32(f, pos + 42) & 0xFFFFFFFFL;
                        long data = local + 30 + int16(f, local + 26) + int16(f, local + 28);
                        return new ApkSound(f, data, length);
                    }
                }
                pos += 46 + nameLength + int16(f, pos + 30) + int16(f, pos + 32);
            }
            throw new FileNotFoundException(entry);
        }

        private static int int16(RandomAccessFile f, long pos) throws Exception {
            f.seek(pos);
            return Short.toUnsignedInt(Short.reverseBytes(f.readShort()));
        }

        private static int int32(RandomAccessFile f, long pos) throws Exception {
            f.seek(pos);
            return Integer.reverseBytes(f.readInt());
        }

        @Override
        public void close() throws Exception {
            file.close();
        }
    }
}
