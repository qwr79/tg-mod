package org.telegram.messenger;

import android.content.Context;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/** [mod] One local Java crash report, independent of Telegram logging and account state. */
public final class StartupCrashReport {
    private static File pending;

    private StartupCrashReport() {}

    static void install(Context context) {
        try {
            Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            File dir = context.getNoBackupFilesDir();
            if (previous == null || dir == null || pending != null) {
                return;
            }
            File file = new File(dir, "last-java-crash");
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                try {
                    String report = format(error);
                    try (DataOutputStream out = new DataOutputStream(new FileOutputStream(file))) {
                        out.writeUTF(report);
                    }
                } catch (Throwable ignored) {
                    // Even if out of memory or storage, let Android handle the original crash.
                } finally {
                    previous.uncaughtException(thread, error);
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

    public static String take() {
        File file = pending;
        if (file == null) {
            return null;
        }
        pending = null; // Never redirect twice, even if deleting the file fails.
        try {
            if (file.isFile()) {
                try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
                    return in.readUTF();
                } finally {
                    file.delete();
                }
            }
        } catch (IOException | SecurityException ignored) {
            // A partial write during process death should not block the next launch.
        }
        return null;
    }
}
