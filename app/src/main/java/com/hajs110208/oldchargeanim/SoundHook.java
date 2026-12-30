package com.hajs110208.oldchargeanim;

import android.media.MediaPlayer;
import android.media.SoundPool;
import android.net.Uri;
import android.os.Looper;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * /system/media/audio/ui 의 시스템 사운드를 모듈에 들어 있는 One UI 6.1 파일로 바꿔 재생한다.
 *
 * 재생하는 쪽(SystemUI, 시스템 프레임워크, 카메라 등)이 모두 SoundPool.load(경로) 또는
 * MediaPlayer.setDataSource(경로/Uri) 로 파일을 열기 때문에, 이 두 곳에서 파일만 바꾼다.
 *
 * 음량은 원래 소리와 똑같이 정해져야 한다. 두 가지를 지킨다.
 *
 * 1) 시스템에는 6.1 소리의 id 를 원래 소리 대신 그대로 넘긴다.
 *    삼성은 소리 id 마다 음량 종류("stv_lock_screen" 등)를 지정하므로, 다른 id 로 몰래 바꿔 재생하면
 *    이 설정이 빠져 최대 크기로 재생될 수 있다.
 * 2) 원래 파일과 6.1 파일의 크기를 재서, 6.1 소리가 더 크면 그만큼 줄여 재생한다.
 *    시스템의 음량은 그 기기의 원래 파일에 맞춰져 있고, 6.1 의 충전 소리처럼 아주 크게 녹음된 파일이 있다.
 *
 * SystemUI 와 시스템 프레임워크는 시작할 때 SoundPool 에 소리를 미리 불러 둔다. 그 뒤에 설정이 바뀌면
 * 반대쪽 소리를 처음 재생할 때 한 번 불러와 쓰므로 다시 시작할 필요가 없다.
 *
 * LSPosed 범위에 들어 있는 앱에서만 동작하며, 실패하면 원래 파일이 그대로 재생된다.
 */
final class SoundHook {

    private static final String TAG = "[OldChargeAnim] ";
    private static final String UI_SOUND_DIR = "media/audio/ui/";
    private static final String PRODUCT_SOUND_DIR = "/product/media/audio/ui/";
    private static final String EXT = ".ogg";

    /** assets/sounds 에 들어 있는 파일 (확장자 제외). */
    private static final String[] SOUNDS = {
            "ChargingStarted", "ChargingStarted_Fast", "LowBattery", "Lock", "Unlock",
            "Screen_Capture", "TW_Volume_control", "TW_Silent_mode_off", "camera_click",
    };
    /** 설정의 시스템 사운드 테마. 파일 이름 뒤에 붙는다. (예: Lock_Calm.ogg) */
    private static final String[] THEMES = {"", "_Calm", "_Fun", "_Retro"};

    /** 크기를 다 잴 때까지 기다리는 시간. 보통은 불러올 때 미리 재 두므로 기다리지 않는다. */
    private static final long GAIN_WAIT_MS = 600;
    /** 크기를 아직 모르거나 재지 못했을 때의 배율. 너무 크게 나는 것보다 작게 나는 편이 낫다. */
    private static final float GAIN_UNKNOWN = 0.25f;
    /** 새로 불러온 소리가 준비될 때까지 기다리는 횟수와 간격. */
    private static final int READY_TRIES = 15;
    private static final long READY_STEP_MS = 20;

    /** 부팅 직후에는 미디어 서비스가 준비되지 않아 실패할 수 있으므로, 다음에 재생할 때 다시 잰다. */
    private static final int MEASURE_TRIES = 3;

    private static String sModulePath;
    /** 이미 로그를 남긴 소리. (같은 줄이 계속 쌓이지 않게 한다) */
    private static final Set<String> LOGGED = new HashSet<>();
    private static boolean sInstalled;

    /** SoundPool 이 시스템에 돌려준 소리 id 하나. */
    private static final class Sound {
        final String path;
        final String name;
        final int priority;
        /** 시스템에 넘긴 id 가 6.1 소리인지. */
        final boolean legacy;
        /** 시스템이 지정한 음량 종류. 없으면 null. */
        String situation;
        /** 설정이 바뀐 뒤 불러온 반대쪽 소리의 id. 0 = 아직 없음, -1 = 쓸 수 없음. */
        int other;

        Sound(String path, String name, int priority, boolean legacy) {
            this.path = path;
            this.name = name;
            this.priority = priority;
            this.legacy = legacy;
        }
    }

    private static final Map<SoundPool, Map<Integer, Sound>> SOUND_IDS = new WeakHashMap<>();
    /** SoundPool.semSetSituationType(int, String). 시스템이 처음 부를 때 채워진다. */
    private static volatile Method sSetSituation;

    /** 6.1 소리를 재생하는 MediaPlayer -> {배율, 앱이 정한 왼쪽 음량, 오른쪽 음량}. */
    private static final Map<MediaPlayer, float[]> PLAYERS =
            Collections.synchronizedMap(new WeakHashMap<MediaPlayer, float[]>());

    /** 원래 파일 경로 -> 6.1 소리에 곱할 배율. */
    private static final Map<String, FutureTask<Float>> GAINS = new HashMap<>();
    /** 원래 파일 경로 -> 크기를 재지 못한 횟수. */
    private static final Map<String, Integer> GAIN_FAILURES = new HashMap<>();
    /** 크기를 재는 스레드. 한 번에 하나씩만 재고, 할 일이 없으면 끝난다. */
    private static final Executor MEASURER = new ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "OneUI61Sound");
                t.setDaemon(true);
                return t;
            });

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
            hookSoundPool();
            hookMediaPlayer();
            XposedBridge.log(TAG + "sounds hooked in " + packageName);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "sound hook failed: " + t);
        }
    }

    // ------------------------------------------------------------------ SoundPool

    private static void hookSoundPool() {
        XposedBridge.hookAllMethods(SoundPool.class, "load", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                String path = loadedPath(param.args);
                String name = match(path);
                if (name == null || !enabled(path)) {
                    return;
                }
                // 이 id 를 시스템이 그대로 쓰므로 음량 종류와 스트림 설정이 모두 원래 소리와 똑같이 적용된다
                SoundPool pool = (SoundPool) param.thisObject;
                Sound sound = new Sound(path, name, (Integer) param.args[1], true);
                int id = loadLegacy(pool, sound);
                if (id != 0) {
                    register(pool, id, sound);
                    param.setResult(id);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                String path = loadedPath(param.args);
                String name = match(path);
                if (name == null || !(param.getResult() instanceof Integer)) {
                    return;
                }
                SoundPool pool = (SoundPool) param.thisObject;
                int id = (Integer) param.getResult();
                if (id != 0 && find(pool, id) == null) {
                    register(pool, id, new Sound(path, name, (Integer) param.args[1], false));
                }
            }
        });
        XposedBridge.hookAllMethods(SoundPool.class, "semSetSituationType", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                // semSetSituationType(int soundID, String type)
                Object[] a = param.args;
                if (a == null || a.length != 2 || !(a[0] instanceof Integer)
                        || !(a[1] instanceof String)) {
                    return;
                }
                SoundPool pool = (SoundPool) param.thisObject;
                Sound sound = find(pool, (Integer) a[0]);
                if (sound == null) {
                    return;
                }
                sSetSituation = (Method) param.method;
                synchronized (sound) {
                    sound.situation = (String) a[1];
                    if (sound.other > 0) {
                        setSituation(pool, sound.other, sound.situation);
                    }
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
                Sound sound = find(pool, (Integer) a[0]);
                if (sound == null) {
                    return;
                }
                float left = (Float) a[1];
                float right = (Float) a[2];
                boolean wanted = ModuleOptions.read(ModulePrefs.LEGACY_SOUNDS);
                if (wanted != sound.legacy) {
                    // 불러온 뒤에 설정이 바뀌었다
                    int other = other(pool, sound);
                    if (other > 0) {
                        float gain = wanted ? gain(sound.name, sound.path) : 1f;
                        int stream = playWhenReady(pool, other, left * gain, right * gain, a);
                        if (stream != 0) {
                            logPlayed(sound, wanted, left, gain);
                            param.setResult(stream);
                            return;
                        }
                    }
                }
                if (sound.legacy) {
                    float gain = gain(sound.name, sound.path);
                    a[1] = left * gain;
                    a[2] = right * gain;
                    logPlayed(sound, true, left, gain);
                }
            }
        });
    }

    /** load(String path, int priority) 의 경로. 다른 load() 이면 null. */
    private static String loadedPath(Object[] a) {
        return a != null && a.length == 2 && a[0] instanceof String && a[1] instanceof Integer
                ? (String) a[0] : null;
    }

    private static void register(SoundPool pool, int id, Sound sound) {
        synchronized (SOUND_IDS) {
            Map<Integer, Sound> ids = SOUND_IDS.get(pool);
            if (ids == null) {
                ids = new HashMap<>();
                SOUND_IDS.put(pool, ids);
            }
            ids.put(id, sound);
        }
    }

    private static Sound find(SoundPool pool, int id) {
        synchronized (SOUND_IDS) {
            Map<Integer, Sound> ids = SOUND_IDS.get(pool);
            return ids == null ? null : ids.get(id);
        }
    }

    /** 반대쪽 소리의 id. 처음이면 불러오고, 시스템이 정한 음량 종류를 똑같이 지정한다. */
    private static int other(SoundPool pool, Sound sound) {
        synchronized (sound) {
            if (sound.other == 0) {
                int id = sound.legacy ? loadOriginal(pool, sound) : loadLegacy(pool, sound);
                if (id != 0 && sound.situation != null
                        && !setSituation(pool, id, sound.situation)) {
                    pool.unload(id); // 음량을 맞출 수 없으면 너무 크게 재생될 수 있으므로 쓰지 않는다
                    id = 0;
                }
                sound.other = id != 0 ? id : -1;
            }
            return sound.other;
        }
    }

    private static boolean setSituation(SoundPool pool, int id, String type) {
        try {
            Method m = sSetSituation;
            m.setAccessible(true);
            m.invoke(pool, id, type);
            return true;
        } catch (Throwable t) {
            logOnce(type, "volume type failed: " + t);
            return false;
        }
    }

    /** 방금 불러온 소리는 준비될 때까지 play() 가 0 을 돌려준다. 끝까지 안 되면 0. */
    private static int playWhenReady(SoundPool pool, int id, float left, float right, Object[] a) {
        for (int i = 0; ; i++) {
            int stream = pool.play(id, left, right, (Integer) a[3], (Integer) a[4], (Float) a[5]);
            if (stream != 0 || i == READY_TRIES || isMainThread()) {
                return stream;
            }
            try {
                Thread.sleep(READY_STEP_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return 0;
            }
        }
    }

    // ------------------------------------------------------------------ MediaPlayer

    private static void hookMediaPlayer() {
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
                MediaPlayer player = (MediaPlayer) param.thisObject;
                String name = match(path);
                if (name == null || !enabled(path)) {
                    forget(player);
                    return;
                }
                try (ApkSound sound = legacySound(name)) {
                    player.setDataSource(sound.file.getFD(), sound.offset, sound.length);
                } catch (Throwable t) {
                    logOnce(path, "failed: " + t);
                    return;
                }
                param.setResult(null);
                float gain = gain(name, path);
                float left = volume(player, "mLeftVolume");
                float right = volume(player, "mRightVolume");
                PLAYERS.put(player, new float[]{gain, left, right});
                player.setVolume(left, right); // 아래 후킹에서 배율이 곱해진다
                logOnce(path, "replaced (MediaPlayer), volume " + left + " x " + gain);
            }
        });
        XposedBridge.hookAllMethods(MediaPlayer.class, "setVolume", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object[] a = param.args;
                MediaPlayer player = (MediaPlayer) param.thisObject;
                float[] state = PLAYERS.get(player);
                if (state == null || a == null) {
                    return;
                }
                if (a.length == 1) {
                    // setVolume(float) 는 안에서 setVolume(float, float) 를 부른다. 두 번 줄이지 않게 바로 넘긴다
                    player.setVolume((Float) a[0], (Float) a[0]);
                    param.setResult(null);
                } else if (a.length == 2) {
                    state[1] = (Float) a[0];
                    state[2] = (Float) a[1];
                    a[0] = state[1] * state[0];
                    a[1] = state[2] * state[0];
                }
            }
        });
    }

    /** 다른 파일을 재생하려고 다시 쓰는 MediaPlayer 면 음량을 원래대로 돌린다. */
    private static void forget(MediaPlayer player) {
        float[] state = PLAYERS.remove(player);
        if (state != null) {
            player.setVolume(state[1], state[2]);
        }
    }

    /** 앱이 파일을 열기 전에 정해 둔 음량. 읽을 수 없으면 기본값. */
    private static float volume(MediaPlayer player, String field) {
        try {
            Field f = Class.forName("android.media.PlayerBase").getDeclaredField(field);
            f.setAccessible(true);
            return f.getFloat(player);
        } catch (Throwable t) {
            return 1f;
        }
    }

    // ------------------------------------------------------------------ 크기 맞추기

    /** 6.1 소리에 곱할 배율. 원래 소리보다 크면 줄이고, 작으면 그대로 둔다. */
    private static float gain(String name, String path) {
        FutureTask<Float> task = measure(name, path);
        if (isMainThread() && !task.isDone()) {
            return GAIN_UNKNOWN;
        }
        try {
            return task.get(GAIN_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return GAIN_UNKNOWN;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return GAIN_UNKNOWN;
        } catch (ExecutionException e) {
            logOnce(path, "loudness check failed: " + e.getCause());
            synchronized (GAINS) {
                int failures = GAIN_FAILURES.getOrDefault(path, 0) + 1;
                GAIN_FAILURES.put(path, failures);
                if (failures < MEASURE_TRIES) {
                    GAINS.remove(path, task);
                }
            }
            return GAIN_UNKNOWN;
        }
    }

    /** 배율을 구하기 시작한다. 성공하면 경로마다 한 번만 잰다. */
    private static FutureTask<Float> measure(final String name, final String path) {
        synchronized (GAINS) {
            FutureTask<Float> task = GAINS.get(path);
            if (task == null) {
                task = new FutureTask<>(() -> compare(name, path));
                GAINS.put(path, task);
                MEASURER.execute(task);
            }
            return task;
        }
    }

    private static float compare(String name, String path) throws Exception {
        double original;
        try (RandomAccessFile file = new RandomAccessFile(originalFile(path), "r")) {
            original = SoundLevel.measure(file.getFD(), 0, file.length());
        }
        if (original <= 0) {
            throw new IllegalStateException("the original sound is silent");
        }
        double legacy;
        try (ApkSound sound = legacySound(name)) {
            legacy = SoundLevel.measure(sound.file.getFD(), sound.offset, sound.length);
        }
        float gain = legacy > original ? (float) Math.sqrt(original / legacy) : 1f;
        logOnce(path, String.format(java.util.Locale.US,
                "loudness original %.1f dB, 6.1 %.1f dB, volume x%.3f",
                10 * Math.log10(original), 10 * Math.log10(legacy), gain));
        return gain;
    }

    /** 삼성의 SoundPool / MediaPlayer 처럼 /product 의 효과음은 /system 에서 찾는다. */
    private static File originalFile(String path) {
        if (path.startsWith("file://")) {
            path = path.substring("file://".length());
        }
        if (path.startsWith(PRODUCT_SOUND_DIR)) {
            File system = new File("/system" + path.substring("/product".length()));
            if (system.exists()) {
                return system;
            }
        }
        return new File(path);
    }

    private static boolean isMainThread() {
        return Looper.myLooper() != null && Looper.myLooper() == Looper.getMainLooper();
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
    private static int loadLegacy(SoundPool pool, Sound sound) {
        try (ApkSound file = legacySound(sound.name)) {
            int id = pool.load(file.file.getFD(), file.offset, file.length, sound.priority);
            logOnce(sound.path, id != 0 ? "loaded 6.1 sound #" + id : "SoundPool refused the file");
            if (id != 0) {
                measure(sound.name, sound.path); // 재생할 때 기다리지 않도록 미리 재 둔다
            }
            return id;
        } catch (Throwable t) {
            logOnce(sound.path, "failed: " + t);
            return 0;
        }
    }

    /** 원래 소리를 SoundPool 에 불러온다. 실패하면 0. */
    private static int loadOriginal(SoundPool pool, Sound sound) {
        try (RandomAccessFile file = new RandomAccessFile(originalFile(sound.path), "r")) {
            return pool.load(file.getFD(), 0, file.length(), sound.priority);
        } catch (Throwable t) {
            logOnce(sound.path, "original failed: " + t);
            return 0;
        }
    }

    private static void logPlayed(Sound sound, boolean legacy, float volume, float gain) {
        logOnce(sound.path, "played " + (legacy ? "6.1" : "original") + " sound, volume "
                + volume + " x " + gain + ", type " + sound.situation);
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
