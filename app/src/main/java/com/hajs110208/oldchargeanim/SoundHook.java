package com.hajs110208.oldchargeanim;

import android.media.MediaPlayer;
import android.media.SoundPool;
import android.net.Uri;

import java.io.FileNotFoundException;
import java.io.RandomAccessFile;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * /system/media/audio/ui 의 시스템 사운드를 모듈에 들어 있는 One UI 6.1 파일로 바꿔 재생한다.
 *
 * 재생하는 쪽(SystemUI, 시스템 프레임워크, 카메라 등)이 모두 SoundPool.load(경로) 또는
 * MediaPlayer.setDataSource(경로/Uri) 로 파일을 열기 때문에, 이 두 곳에서 파일만 바꾼다.
 *
 * SystemUI 와 시스템 프레임워크는 시작할 때 SoundPool 에 소리를 미리 불러 두므로, 원래 소리와 6.1 소리를
 * 함께 불러 두고 재생하는 순간의 설정에 따라 고른다. 그래서 설정을 바꿔도 다시 시작할 필요가 없다.
 *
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
    /** 소리를 미리 불러 두는 프로세스인지. (SystemUI, 시스템 프레임워크) */
    private static boolean sPreloads;

    /** SoundPool 별로 원래 소리 id -> 함께 불러 둔 6.1 소리 id. */
    private static final Map<SoundPool, Map<Integer, Integer>> PRELOADED = new WeakHashMap<>();

    private SoundHook() {}

    static void setModulePath(String path) {
        sModulePath = path;
    }

    static synchronized void install(String packageName) {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        sPreloads = ModulePrefs.SYSTEM_UI.equals(packageName) || "android".equals(packageName);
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
                    String name = match(path);
                    if (name == null || preloads(name) || !enabled(path)) {
                        return;
                    }
                    // 재생할 때마다 새로 불러오는 소리: 파일만 바꾼다
                    int id = loadLegacy((SoundPool) param.thisObject, path, name, (Integer) a[1]);
                    if (id != 0) {
                        param.setResult(id);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object[] a = param.args;
                    if (a == null || a.length != 2 || !(a[0] instanceof String)
                            || !(param.getResult() instanceof Integer)
                            || (Integer) param.getResult() == 0) {
                        return;
                    }
                    String path = (String) a[0];
                    String name = match(path);
                    if (name == null || !preloads(name)) {
                        return;
                    }
                    SoundPool pool = (SoundPool) param.thisObject;
                    int id = loadLegacy(pool, path, name, (Integer) a[1]);
                    if (id != 0) {
                        synchronized (PRELOADED) {
                            Map<Integer, Integer> ids = PRELOADED.get(pool);
                            if (ids == null) {
                                ids = new HashMap<>();
                                PRELOADED.put(pool, ids);
                            }
                            ids.put((Integer) param.getResult(), id);
                        }
                    }
                }
            });
            // 삼성은 소리 id 마다 음량 종류("stv_lock_screen" 등)를 지정해 크기를 낮춘다.
            // 6.1 소리에도 똑같이 지정하지 않으면 최대 크기로 재생된다.
            XposedBridge.hookAllMethods(SoundPool.class, "semSetSituationType", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    // semSetSituationType(int soundID, String type)
                    Object[] a = param.args;
                    if (a == null || a.length == 0 || !(a[0] instanceof Integer)) {
                        return;
                    }
                    SoundPool pool = (SoundPool) param.thisObject;
                    Integer legacy = legacyId(pool, (Integer) a[0]);
                    if (legacy == null) {
                        return;
                    }
                    try {
                        Object[] copy = a.clone();
                        copy[0] = legacy;
                        Method m = (Method) param.method;
                        m.setAccessible(true);
                        m.invoke(pool, copy);
                    } catch (Throwable t) {
                        // 음량을 맞출 수 없으면 너무 크게 재생될 수 있으므로 원래 소리를 쓴다
                        synchronized (PRELOADED) {
                            Map<Integer, Integer> ids = PRELOADED.get(pool);
                            if (ids != null) {
                                ids.remove((Integer) a[0]);
                            }
                        }
                        logOnce("#" + a[0], "volume type failed, keeping the original: " + t);
                    }
                }
            });
            XposedBridge.hookAllMethods(SoundPool.class, "play", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // play(int soundID, float left, float right, int priority, int loop, float rate)
                    Object[] a = param.args;
                    if (a == null || a.length != 6 || !(a[0] instanceof Integer)) {
                        return;
                    }
                    SoundPool pool = (SoundPool) param.thisObject;
                    Integer legacy = legacyId(pool, (Integer) a[0]);
                    if (legacy == null || !ModuleOptions.read(ModulePrefs.LEGACY_SOUNDS)) {
                        return;
                    }
                    int stream = pool.play(legacy, (Float) a[1], (Float) a[2],
                            (Integer) a[3], (Integer) a[4], (Float) a[5]);
                    logOnce("#" + a[0], stream != 0 ? "played 6.1 sound #" + legacy
                            : "6.1 sound #" + legacy + " is not ready");
                    if (stream != 0) {
                        param.setResult(stream); // 아직 준비되지 않았으면 원래 소리를 재생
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
                    String name = match(path);
                    if (name == null || !enabled(path)) {
                        return;
                    }
                    try (ApkSound sound = legacySound(name)) {
                        ((MediaPlayer) param.thisObject).setDataSource(
                                sound.file.getFD(), sound.offset, sound.length);
                        logOnce(path, "replaced (MediaPlayer)");
                        param.setResult(null);
                    } catch (Throwable t) {
                        logOnce(path, "failed: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + "sounds hooked in " + packageName);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "sound hook failed: " + t);
        }
    }

    /**
     * 미리 컴파일된 SystemUI 에는 load()/play()/setDataSource() 가 호출한 쪽에 합쳐져(인라인) 후킹을 지나치는
     * 경우가 있을 수 있다. 소리를 쓰는 메서드의 최적화를 풀어 항상 후킹을 거치게 한다.
     */
    static void deoptimizeCallers(String packageName, ClassLoader cl) {
        String[][] callers;
        if (ModulePrefs.SYSTEM_UI.equals(packageName)) {
            callers = new String[][]{
                    {"com.android.systemui.keyguard.KeyguardViewMediator", "setupLocked"},
                    {"com.android.systemui.keyguard.KeyguardViewMediatorHelperImpl$playSound$1", "run"},
                    {"com.android.systemui.keyguard.SafeUIKeyguardViewMediator", "setupLocked"},
                    {"com.android.systemui.keyguard.SafeUIKeyguardViewMediator$$ExternalSyntheticLambda8",
                            "run"},
                    {"com.android.systemui.volume.util.SoundPoolWrapper$makeSound$1", "run"},
                    {"com.android.systemui.volume.util.SoundPoolWrapper$playSound$1", "run"},
                    {"com.android.systemui.volume.util.SoundPoolWrapper$playSound$2", "run"},
                    {"com.android.systemui.screenshot.sep.ScreenshotCaptureSound", "play"},
                    {"com.android.systemui.media.NotificationPlayer$CreationAndCompletionThread", "run"},
            };
        } else if ("android".equals(packageName)) {
            callers = new String[][]{{"com.android.server.audio.SoundEffectsHelper", null}};
        } else {
            return;
        }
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
                    if (c[1] == null || m.getName().equals(c[1]) || m.getName().startsWith(c[1] + "$")) {
                        if (Modifier.isAbstract(m.getModifiers())
                                || Modifier.isNative(m.getModifiers())) {
                            continue;
                        }
                        deoptimize.invoke(null, m);
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + "deoptimize failed (" + c[0] + "): " + t);
            }
        }
    }

    /** 함께 불러 둔 6.1 소리의 id. 없으면 null. */
    private static Integer legacyId(SoundPool pool, int original) {
        synchronized (PRELOADED) {
            Map<Integer, Integer> ids = PRELOADED.get(pool);
            return ids == null ? null : ids.get(original);
        }
    }

    private static boolean preloads(String name) {
        // 화면 캡처 소리만 재생 직전에 불러오고, 다 불러오면 바로 재생한다
        return sPreloads && !"Screen_Capture".equals(name);
    }

    private static boolean enabled(String path) {
        boolean on = ModuleOptions.read(ModulePrefs.LEGACY_SOUNDS);
        if (!on) {
            logOnce(path, "option is off");
        }
        return on;
    }

    private static ApkSound legacySound(String name) throws Exception {
        return ApkSound.open(sModulePath, "assets/sounds/" + name + EXT);
    }

    /** 6.1 소리를 SoundPool 에 불러온다. 실패하면 0. */
    private static int loadLegacy(SoundPool pool, String path, String name, int priority) {
        try (ApkSound sound = legacySound(name)) {
            int id = pool.load(sound.file.getFD(), sound.offset, sound.length, priority);
            logOnce(path, id != 0 ? "loaded 6.1 sound #" + id : "SoundPool refused the file");
            return id;
        } catch (Throwable t) {
            logOnce(path, "failed: " + t);
            return 0;
        }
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
