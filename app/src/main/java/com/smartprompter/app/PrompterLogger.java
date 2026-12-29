package com.smartprompter.app;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.Debug;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 轻量级提词运行日志管理器：
 * 仅保留最近 3 次提词运行日志，单线程异步写盘（零主线程阻塞/零帧率损耗），严格按会话隔离。
 */
public class PrompterLogger {

    private static final int MAX_SESSIONS = 3;
    private static final ThreadLocal<SimpleDateFormat> TIME_FMT =
            new ThreadLocal<SimpleDateFormat>() {
                @Override
                protected SimpleDateFormat initialValue() {
                    return new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault());
                }
            };
    private static final ThreadLocal<SimpleDateFormat> FILE_FMT =
            new ThreadLocal<SimpleDateFormat>() {
                @Override
                protected SimpleDateFormat initialValue() {
                    return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault());
                }
            };
    private static final ThreadLocal<SimpleDateFormat> FULL_FMT =
            new ThreadLocal<SimpleDateFormat>() {
                @Override
                protected SimpleDateFormat initialValue() {
                    return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());
                }
            };

    private static final Object FILE_LOCK = new Object();
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PrompterLogger-IO");
        t.setDaemon(true);
        return t;
    });

    private static volatile boolean sessionActive = false;
    private static volatile File currentLogFile = null;

    private static final Debug.MemoryInfo procMemInfo = new Debug.MemoryInfo();
    private static final ActivityManager.MemoryInfo sysMemInfo = new ActivityManager.MemoryInfo();

    private static File getLogDir(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "prompter_logs");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private static void appendLineToFile(File file, String content) {
        if (file == null || content == null || content.isEmpty()) return;
        synchronized (FILE_LOCK) {
            try (FileOutputStream fos = new FileOutputStream(file, true)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } catch (Exception ignored) {}
        }
    }

    public static void startNewSession(Context ctx, String appVersion, int scriptLen,
                                       int speed, int fontSize, float lineSpacing,
                                       boolean mirror, boolean aiFollow, boolean btMic) {
        final Context appCtx = ctx.getApplicationContext();
        final Date now = new Date();
        final String fileTag = FILE_FMT.get().format(now);
        final String fullTime = FULL_FMT.get().format(now);

        String threadsSnapshot = "";
        try {
            java.util.Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            StringBuilder ts = new StringBuilder("ActiveThreads(" + all.size() + "): ");
            for (Thread t : all.keySet()) {
                ts.append(t.getName()).append(", ");
            }
            threadsSnapshot = ts.toString();
        } catch (Exception ignored) {}
        final String finalThreadsSnapshot = threadsSnapshot;

        sessionActive = true;
        IO_EXEC.execute(() -> {
            File dir = getLogDir(appCtx);
            String name = "session_" + fileTag + ".log";
            File newFile = new File(dir, name);
            // 防止同一秒内连续重启会话文件名冲突覆盖/混写
            int suffix = 1;
            while (newFile.exists() && suffix < 100) {
                newFile = new File(dir, "session_" + fileTag + "_" + suffix + ".log");
                suffix++;
            }
            synchronized (FILE_LOCK) {
                currentLogFile = newFile;
                trimOldSessions(dir, newFile);
            }

            StringBuilder header = new StringBuilder();
            header.append("=== 提词会话开始 ").append(fullTime).append(" ===\n");
            header.append("App: ").append(appVersion)
                    .append(" | Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                    .append(" (Android ").append(Build.VERSION.RELEASE).append(")\n");
            header.append("Script: ").append(scriptLen).append(" chars | Speed=").append(speed)
                    .append(" | Font=").append(fontSize).append("sp | LineSpacing=")
                    .append(String.format(Locale.US, "%.2fx", lineSpacing))
                    .append(" | Mirror=").append(mirror)
                    .append(" | AI=").append(aiFollow)
                    .append(" | BtMic=").append(btMic).append("\n");
            if (!finalThreadsSnapshot.isEmpty()) {
                header.append(finalThreadsSnapshot).append("\n");
            }
            appendLineToFile(newFile, header.toString());
        });
    }

    public static void logEvent(Context ctx, String event) {
        if (!sessionActive || event == null) return;
        final String nowTime = TIME_FMT.get().format(new Date());
        IO_EXEC.execute(() -> {
            File f = currentLogFile;
            if (f == null) return;
            appendLineToFile(f, "[" + nowTime + "] " + event + "\n");
        });
    }

    public static void logHeartbeat(Context ctx, int fps, long maxFrameMs, int jankFrames,
                                    boolean playing, int progressPct) {
        if (!sessionActive) return;
        final Context appCtx = ctx.getApplicationContext();
        final String nowTime = TIME_FMT.get().format(new Date());
        IO_EXEC.execute(() -> {
            File f = currentLogFile;
            if (f == null) return;

            Runtime rt = Runtime.getRuntime();
            long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L);
            long maxMb = rt.maxMemory() / (1024L * 1024L);
            long nativeMb = Debug.getNativeHeapAllocatedSize() / (1024L * 1024L);

            long totalPssMb = 0;
            String graphicsMb = "0";
            try {
                Debug.getMemoryInfo(procMemInfo);
                totalPssMb = procMemInfo.getTotalPss() / 1024L;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    String gKb = procMemInfo.getMemoryStat("summary.graphics");
                    if (gKb != null && !gKb.isEmpty()) {
                        graphicsMb = String.valueOf(Long.parseLong(gKb) / 1024L);
                    }
                }
            } catch (Exception ignored) {}

            long sysAvailMb = -1;
            try {
                ActivityManager am = (ActivityManager) appCtx.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    am.getMemoryInfo(sysMemInfo);
                    sysAvailMb = sysMemInfo.availMem / (1024L * 1024L);
                }
            } catch (Exception ignored) {}

            int threads = Thread.activeCount();
            StringBuilder line = new StringBuilder();
            line.append("[").append(nowTime).append("] FPS=").append(fps)
                    .append(" | MaxFrame=").append(maxFrameMs).append("ms")
                    .append(" | Jank=").append(jankFrames)
                    .append(" | 播放=").append(playing)
                    .append(" | 进度=").append(progressPct).append("%")
                    .append(" | Java=").append(usedMb).append("/").append(maxMb).append("M")
                    .append(" | Native=").append(nativeMb).append("M")
                    .append(" | Graphics=").append(graphicsMb).append("M")
                    .append(" | PSS=").append(totalPssMb).append("M")
                    .append(" | SysAvail=").append(sysAvailMb).append("M")
                    .append(" | Threads=").append(threads);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    String gcCnt = Debug.getRuntimeStat("art.gc.gc-count");
                    String allocB = Debug.getRuntimeStat("art.gc.bytes-allocated");
                    long allocMb = (allocB != null && !allocB.isEmpty())
                            ? Long.parseLong(allocB) / (1024L * 1024L) : 0L;
                    String mJava = procMemInfo.getMemoryStat("summary.java-heap");
                    String mNative = procMemInfo.getMemoryStat("summary.native-heap");
                    String mOther = procMemInfo.getMemoryStat("summary.private-other");
                    line.append(" | GC=").append(gcCnt).append(" Alloc=").append(allocMb).append("M")
                            .append(" (J:").append(mJava).append("K N:").append(mNative)
                            .append("K O:").append(mOther).append("K)");
                }
            } catch (Exception ignored) {}
            line.append("\n");
            appendLineToFile(f, line.toString());
        });
    }

    public static void endSession(Context ctx, String reason) {
        if (!sessionActive) return;
        sessionActive = false;
        final String nowTime = TIME_FMT.get().format(new Date());
        IO_EXEC.execute(() -> {
            File f;
            synchronized (FILE_LOCK) {
                f = currentLogFile;
                currentLogFile = null;
            }
            if (f != null) {
                appendLineToFile(f, "[" + nowTime + "] 会话结束: " + reason + "\n");
            }
        });
    }

    /**
     * 崩溃同步落盘：仅供 UncaughtExceptionHandler 在进程被杀前调用。
     */
    public static void logCrashSync(Context ctx, String trace) {
        sessionActive = false;
        if (trace == null || trace.isEmpty()) return;
        File f = currentLogFile;
        if (f == null) {
            File dir = getLogDir(ctx);
            File[] files = dir.listFiles((d, name) -> name.endsWith(".log"));
            if (files != null && files.length > 0) {
                Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
                f = files[0];
            }
        }
        if (f != null) {
            String nowTime = TIME_FMT.get().format(new Date());
            appendLineToFile(f, "[" + nowTime + "] CRASH: " + trace + "\n");
        }
    }

    public static void flush(Context ctx) {
        try {
            IO_EXEC.submit(() -> {}).get(1500, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {}
    }

    private static void trimOldSessions(File dir, File keepFile) {
        File[] files = dir.listFiles((d, name) -> name.endsWith(".log"));
        if (files == null) return;
        int limit = (keepFile != null && !keepFile.exists()) ? (MAX_SESSIONS - 1) : MAX_SESSIONS;
        if (files.length <= limit) return;
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        int toDelete = files.length - limit;
        for (int i = 0; i < files.length && toDelete > 0; i++) {
            if (keepFile != null && files[i].equals(keepFile)) continue;
            if (files[i].delete()) {
                toDelete--;
            }
        }
    }

    public static String getRecentLogsCombined(Context ctx) {
        flush(ctx);
        File dir = getLogDir(ctx);
        File[] files = dir.listFiles((d, name) -> name.endsWith(".log"));
        if (files == null || files.length == 0) {
            return "暂无提词运行日志（开始一次提词后会自动记录最近 3 次会话）。";
        }
        Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName())); // 最新的在前
        StringBuilder sb = new StringBuilder();
        int count = Math.min(MAX_SESSIONS, files.length);
        synchronized (FILE_LOCK) {
            for (int i = 0; i < count; i++) {
                sb.append("----------------------------------------\n");
                sb.append("记录 #").append(i + 1).append(" (").append(files[i].getName()).append(")\n");
                sb.append("----------------------------------------\n");
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(new FileInputStream(files[i]), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line).append("\n");
                    }
                } catch (Exception e) {
                    sb.append("读取失败: ").append(e.getMessage()).append("\n");
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    public static void clearAllLogs(Context ctx) {
        sessionActive = false;
        flush(ctx);
        synchronized (FILE_LOCK) {
            currentLogFile = null;
            File dir = getLogDir(ctx);
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) f.delete();
            }
        }
    }
}
