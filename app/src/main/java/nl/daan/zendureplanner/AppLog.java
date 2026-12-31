package nl.daan.zendureplanner;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Bestandskant van het uitvallog (v9): gebeurtenissen in
 * filesDir/uitvallog.txt, hartslag-tijdstempel in SharedPreferences
 * "planner" (sleutel heartbeat_ms), crash-stacktrace in
 * filesDir/crash.txt. Pure tel-/gatlogica zit in OutageLog.
 */
public class AppLog {
    private static final String EVENTS_FILE = "uitvallog.txt";
    private static final String CRASH_FILE = "crash.txt";
    private static final int MAX_EVENTS_BYTES = 256 * 1024;

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("planner", Context.MODE_PRIVATE);
    }

    public static synchronized void appendEvent(Context ctx, String type,
                                                String detail) {
        try {
            File f = new File(ctx.getFilesDir(), EVENTS_FILE);
            String line = OutageLog.format(new OutageLog.Event(
                    System.currentTimeMillis(), type, detail)) + "\n";
            // Begrens de groei: bij te groot bestand de oudste helft weg.
            if (f.exists() && f.length() > MAX_EVENTS_BYTES) {
                String old = readFile(f);
                int cut = old.indexOf('\n', old.length() / 2);
                writeFile(f, cut >= 0 ? old.substring(cut + 1) : "", false);
            }
            writeFile(f, line, true);
        } catch (Exception ignored) { }
    }

    public static List<OutageLog.Event> readEvents(Context ctx) {
        try {
            return OutageLog.parse(readFile(new File(ctx.getFilesDir(), EVENTS_FILE)));
        } catch (Exception e) {
            return OutageLog.parse("");
        }
    }

    public static String readEventsText(Context ctx) {
        try {
            String s = readFile(new File(ctx.getFilesDir(), EVENTS_FILE));
            return s.isEmpty() ? "(uitvallog leeg)" : s;
        } catch (Exception e) {
            return "(uitvallog niet leesbaar: " + e.getMessage() + ")";
        }
    }

    public static void clearEvents(Context ctx) {
        try { writeFile(new File(ctx.getFilesDir(), EVENTS_FILE), "", false); }
        catch (Exception ignored) { }
    }

    public static long lastHeartbeatMs(Context ctx) {
        return prefs(ctx).getLong("heartbeat_ms", 0);
    }

    public static void heartbeat(Context ctx) {
        prefs(ctx).edit().putLong("heartbeat_ms", System.currentTimeMillis()).apply();
    }

    public static void clearHeartbeat(Context ctx) {
        prefs(ctx).edit().putLong("heartbeat_ms", 0).apply();
    }

    /**
     * Schrijft bij een onafgevangen fout eerst een CRASH-gebeurtenis en de
     * stacktrace weg, en geeft daarna door aan de standaard-handler
     * (de app sterft dus gewoon, maar niet stil).
     */
    public static void installCrashHandler(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        if (prev instanceof CrashHandler) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(app, prev));
    }

    private static class CrashHandler implements Thread.UncaughtExceptionHandler {
        private final Context app;
        private final Thread.UncaughtExceptionHandler prev;
        CrashHandler(Context app, Thread.UncaughtExceptionHandler prev) {
            this.app = app;
            this.prev = prev;
        }
        public void uncaughtException(Thread t, Throwable e) {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                appendEvent(app, "CRASH",
                        t.getName() + ": " + e.getClass().getSimpleName()
                                + " " + String.valueOf(e.getMessage()));
                writeFile(new File(app.getFilesDir(), CRASH_FILE),
                        sw.toString(), false);
            } catch (Exception ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
        }
    }

    public static String readCrashText(Context ctx) {
        try {
            return readFile(new File(ctx.getFilesDir(), CRASH_FILE));
        } catch (Exception e) {
            return "";
        }
    }

    private static String readFile(File f) throws Exception {
        if (!f.exists()) return "";
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[(int) Math.min(f.length(), 1024 * 1024)];
            int n = 0, r;
            while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0)
                n += r;
            return new String(buf, 0, n, StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    private static void writeFile(File f, String text, boolean append)
            throws Exception {
        FileOutputStream out = new FileOutputStream(f, append);
        try {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } finally {
            out.close();
        }
    }
}
