package org.telegram.messenger;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

/** [mod] Local diagnostics independent of Telegram logging and account state. */
public final class StartupCrashReport {
    private static File pending;
    private static boolean checked;

    private StartupCrashReport() {}

    static void install(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= 28 && Process.isIsolated()) {
                return;
            }
            Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            File dir = context.getNoBackupFilesDir();
            if (dir == null || pending != null) {
                return;
            }
            File file = new File(dir, "last-java-crash");
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                try {
                    String report;
                    try {
                        report = format(error);
                    } catch (Throwable unavailable) {
                        report = error.getClass().getName();
                    }
                    try (DataOutputStream out = new DataOutputStream(new FileOutputStream(file))) {
                        out.writeUTF(report);
                    }
                } catch (Throwable ignored) {
                    // Even if out of memory or storage, let Android handle the original crash.
                } finally {
                    if (previous != null) {
                        previous.uncaughtException(thread, error);
                    } else {
                        // No handler to chain to. Calling ThreadGroup here would recurse.
                        Process.killProcess(Process.myPid());
                        System.exit(10);
                    }
                }
            });
            pending = file;
        } catch (RuntimeException ignored) {
            // Diagnostics must never be a prerequisite for startup.
        }
    }

    // Messages, thread names and suppressed exceptions can contain private data.
    // Show the innermost cause first so it fits in a phone screenshot.
    private static String format(Throwable error) {
        StringBuilder text = new StringBuilder();
        for (int depth = 0; depth < 6; depth++) {
            Throwable cause = error.getCause();
            if (cause == null || cause == error) {
                break;
            }
            error = cause;
        }
        text.append(error.getClass().getName());
        StackTraceElement[] frames = error.getStackTrace();
        for (int i = 0; i < Math.min(frames.length, 32) && text.length() < 8000; i++) {
            StackTraceElement frame = frames[i];
            text.append("\n\n").append(frame.getClassName()).append('.')
                    .append(frame.getMethodName()).append("  L").append(frame.getLineNumber());
        }
        return text.substring(0, Math.min(text.length(), 8192));
    }

    public static String take(Context context) {
        if (checked) {
            return null;
        }
        checked = true; // Never redirect twice, even if deleting the file fails.
        File file = pending;
        try {
            if (file != null && file.isFile()) {
                try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
                    return in.readUTF();
                } finally {
                    file.delete();
                }
            }
        } catch (IOException | SecurityException ignored) {
            // A partial write during process death should not block the next launch.
        }
        return Build.VERSION.SDK_INT >= 30 ? lastExit(context) : null;
    }

    // A native crash or ANR bypasses the Java handler. Only consider the latest
    // exit of this installation's main process. Never read traces or descriptions.
    @android.annotation.TargetApi(30)
    private static String lastExit(Context context) {
        try {
            String pkg = context.getPackageName();
            ActivityManager manager = context.getSystemService(ActivityManager.class);
            if (manager == null) {
                return null;
            }
            List<ApplicationExitInfo> exits = manager.getHistoricalProcessExitReasons(pkg, 0, 1);
            if (exits.isEmpty()) {
                return null;
            }
            ApplicationExitInfo exit = exits.get(0);
            if (!pkg.equals(exit.getProcessName())) {
                return null;
            }
            String summary;
            switch (exit.getReason()) {
                case ApplicationExitInfo.REASON_CRASH_NATIVE:
                    summary = "Android 系统记录：原生代码崩溃，状态码 " + exit.getStatus();
                    break;
                case ApplicationExitInfo.REASON_ANR:
                    summary = "Android 系统记录：应用无响应（ANR）";
                    break;
                case ApplicationExitInfo.REASON_CRASH:
                    summary = "Android 系统记录：应用崩溃，未取得 Java 堆栈";
                    break;
                default:
                    return null;
            }
            return exit.getTimestamp() > context.getPackageManager().getPackageInfo(pkg, 0).lastUpdateTime
                    ? summary : null;
        } catch (RuntimeException | PackageManager.NameNotFoundException ignored) {
            return null;
        }
    }
}
