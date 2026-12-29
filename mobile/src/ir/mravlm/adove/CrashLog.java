package ir.mravlm.adove;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** ثبت خطاهای کشنده در فایل crash.txt تا رفع اشکال روی گوشی ساده باشد. */
final class CrashLog {

    private CrashLog() {
    }

    static void install(final Context context) {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable throwable) {
                try {
                    File dir = context.getExternalFilesDir(null);
                    File file = new File(dir == null ? context.getFilesDir() : dir, "ADOVE-crash.txt");
                    StringWriter sw = new StringWriter();
                    PrintWriter pw = new PrintWriter(sw);
                    pw.println(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
                    pw.println("thread: " + thread.getName());
                    throwable.printStackTrace(pw);
                    pw.flush();
                    try (FileOutputStream out = new FileOutputStream(file, true)) {
                        out.write(sw.toString().getBytes());
                    }
                } catch (Throwable ignored) {
                }
                if (previous != null) {
                    previous.uncaughtException(thread, throwable);
                }
            }
        });
    }
}
