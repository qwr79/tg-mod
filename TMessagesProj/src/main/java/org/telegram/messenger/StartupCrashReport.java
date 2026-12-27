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
import java.nio.charset.StandardCharsets;
import java.util.List;

/** [mod] Local diagnostics independent of Telegram logging and account state. */
public final class StartupCrashReport {
    private static final String FILE_JAVA = "last-java-crash";
    private static final String FILE_CLASS = "last-java-crash.class";
    private static final String FILE_STAGE = "startup-stage";
    private static final String FILE_SHOWN_EXIT = "shown-exit";

    private static File dir;
    private static File javaFile;
    private static File classFile;
    private static File stageFile;
    private static File shownExitFile;
    private static boolean checked;
    private static String previousStage;
    private static volatile String lastStage;

    private StartupCrashReport() {}

    static void install(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= 28 && Process.isIsolated()) {
                return;
            }
            File d = context.getNoBackupFilesDir();
            if (d == null) {
                return;
            }
            dir = d;
            javaFile = new File(d, FILE_JAVA);
            classFile = new File(d, FILE_CLASS);
            stageFile = new File(d, FILE_STAGE);
            shownExitFile = new File(d, FILE_SHOWN_EXIT);

            // Read the previous process's final stage before starting to overwrite it.
            previousStage = readStage(stageFile);

            Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                try {
                    writeCrash(thread, error);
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
        } catch (Throwable ignored) {
            // Diagnostics must never be a prerequisite for startup.
        }
    }

    private static void writeCrash(Thread thread, Throwable error) {
        String stage = lastStage;
        String report;
        try {
            report = format(thread, error, stage);
        } catch (Throwable unavailable) {
            report = error.getClass().getName();
        }
        final String finalReport = report;
        try {
            writeAtomically(javaFile, out -> {
                DataOutputStream dataOut = new DataOutputStream(out);
                dataOut.writeUTF(finalReport);
                dataOut.flush();
            });
        } catch (Throwable ignored) {
            // Fallback: class name only, plain text.
            try {
                writeAtomically(classFile, out -> out.write(error.getClass().getName().getBytes(StandardCharsets.UTF_8)));
            } catch (Throwable ignored2) {
                // Nothing more we can do.
            }
        }
    }

    private static String sanitize(String message) {
        if (message == null) {
            return "";
        }
        String cleaned = message.replaceAll("/(storage|data|sdcard|mnt|system|proc)/\\S*", "<path>");
        if (cleaned.length() > 500) {
            cleaned = cleaned.substring(0, 500);
        }
        return cleaned;
    }

    private static String format(Thread thread, Throwable error, String stage) {
        StringBuilder text = new StringBuilder();
        String threadName = thread != null ? thread.getName() : null;
        text.append("线程：").append(threadName == null ? "（未知）" : threadName).append('\n');

        // Walk the cause chain outer -> inner, guarding against cycles, up to 6 levels.
        Throwable current = error;
        int levels = 0;
        while (current != null && levels < 6) {
            text.append('\n').append(current.getClass().getName());
            String message = sanitize(current.getMessage());
            if (!message.isEmpty()) {
                text.append(": ").append(message);
            }
            StackTraceElement[] frames = current.getStackTrace();
            for (int i = 0; i < Math.min(frames.length, 16); i++) {
                StackTraceElement frame = frames[i];
                text.append("\n  ").append(frame.getClassName()).append('.')
                        .append(frame.getMethodName()).append("  L").append(frame.getLineNumber());
            }
            Throwable cause = current.getCause();
            if (cause == current) {
                break;
            }
            if (cause != null) {
                text.append("\n  Caused by:");
            }
            current = cause;
            levels++;
        }

        text.append("\n\n最后到达阶段：").append(stage == null ? "（未记录）" : stage);
        int max = Math.min(text.length(), 8000);
        return text.substring(0, max);
    }

    private static String readStage(File file) {
        try {
            if (file != null && file.isFile()) {
                byte[] data = readAll(file);
                if (data != null && data.length > 0) {
                    return new String(data, StandardCharsets.UTF_8);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Public so that other packages can report progress without touching diagnostics internals. */
    public static void markStage(String stage) {
        try {
            lastStage = stage;
            if (stageFile != null) {
                writeAtomically(stageFile, out -> out.write(stage.getBytes(StandardCharsets.UTF_8)));
            }
        } catch (Throwable ignored) {
            // Never let diagnostics fail the app.
        }
    }

    private interface Writer {
        void write(FileOutputStream out) throws IOException;
    }

    private static void writeAtomically(File target, Writer writer) throws IOException {
        if (target == null) {
            throw new IOException("no dir");
        }
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            writer.write(out);
            out.flush();
            out.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            // Best-effort cleanup; the target may still be valid from before.
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("rename failed");
        }
    }

    private static byte[] readAll(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            long len = file.length();
            if (len <= 0 || len > 64 * 1024) {
                return null;
            }
            byte[] data = new byte[(int) len];
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            if (off == 0) {
                return null;
            }
            if (off == data.length) {
                return data;
            }
            byte[] trimmed = new byte[off];
            System.arraycopy(data, 0, trimmed, 0, off);
            return trimmed;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static String take(Context context) {
        try {
            if (checked) {
                return null;
            }
            checked = true; // Never redirect twice, even if deleting the file fails.
            if (dir == null) {
                try {
                    File d = context.getNoBackupFilesDir();
                    if (d != null) {
                        dir = d;
                        javaFile = new File(d, FILE_JAVA);
                        classFile = new File(d, FILE_CLASS);
                        stageFile = new File(d, FILE_STAGE);
                        shownExitFile = new File(d, FILE_SHOWN_EXIT);
                    }
                } catch (Throwable ignored) {
                }
            }

            String javaReport = readAndDeleteJava();
            if (javaReport != null) {
                return javaReport;
            }

            String classReport = readAndDeleteClass();
            if (classReport != null) {
                return classReport;
            }

            return Build.VERSION.SDK_INT >= 30 ? lastExit(context) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readAndDeleteJava() {
        try {
            if (javaFile != null && javaFile.isFile()) {
                try (DataInputStream in = new DataInputStream(new FileInputStream(javaFile))) {
                    String report = in.readUTF();
                    //noinspection ResultOfMethodCallIgnored
                    javaFile.delete();
                    return report;
                } catch (Throwable readFailed) {
                    //noinspection ResultOfMethodCallIgnored
                    javaFile.delete();
                    return null;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String readAndDeleteClass() {
        try {
            if (classFile != null && classFile.isFile()) {
                byte[] data = readAll(classFile);
                //noinspection ResultOfMethodCallIgnored
                classFile.delete();
                if (data != null && data.length > 0) {
                    return "上次运行时应用意外退出\n\n"
                            + new String(data, StandardCharsets.UTF_8)
                            + "\n\n最后到达阶段：" + (previousStage == null ? "（未记录）" : previousStage);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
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
            long ts = exit.getTimestamp();
            if (ts <= context.getPackageManager().getPackageInfo(pkg, 0).lastUpdateTime) {
                return null;
            }
            // Watermark: do not show the same exit twice.
            String lastShown = readStage(shownExitFile);
            String thisShown = Long.toString(ts);
            if (thisShown.equals(lastShown)) {
                return null;
            }
            // Persist the watermark before showing so that a crash during display doesn't loop.
            try {
                writeAtomically(shownExitFile, out -> out.write(thisShown.getBytes(StandardCharsets.UTF_8)));
            } catch (Throwable ignored) {
                // If we can't persist the watermark, prefer to still show the report once.
            }
            return summary
                    + "\n\n最后到达阶段：" + (previousStage == null ? "（未记录）" : previousStage);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
