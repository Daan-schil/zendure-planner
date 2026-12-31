package nl.daan.zendureplanner;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground service voor de automatische aansturing (v9). Draait door
 * met scherm uit / app op de achtergrond, start na reboot via
 * BootReceiver, en herstart zichzelf via START_STICKY als Android hem
 * doodt. Elke start: uitvalgatherkenning, startreden loggen, eerst 0 W
 * sturen, apparaatgrenzen (minSoc/socSet) zetten, dan pas regelen.
 *
 * Regellus elke ~10 s: P1 + Zendure uitlezen, setpoint via Regulator,
 * alleen sturen bij wijziging > 20 W of verversen elke 60 s (setpoint
 * vervalt live-bewezen niet binnen 10 min, verversen is dus alleen een
 * vangnet). Watchdog: P1-data of Zendure > 30 s onbereikbaar = 0 W en
 * pauzeren tot data terug is. Structurele afwijking tussen commando en
 * gemeten vermogen (mogelijk HEMS weer aan) = stoppen met sturen.
 */
public class ControlService extends Service {
    public static final String EXTRA_REASON = "start_reason";
    private static final int NOTIF_ID = 9;
    private static final String CHANNEL_ID = "aansturing";
    private static final long LOOP_MS = 10000;
    private static final long HEARTBEAT_MS = 60000;
    private static final long REFRESH_SETPOINT_MS = 60000;
    private static final long PLAN_RECOMPUTE_MS = 5 * 60000L;
    private static final long CACHE_REFRESH_MS = 60 * 60000L;

    private volatile boolean running = false;
    private Thread thread;
    private SharedPreferences prefs;

    private int currentSetpointW = 0;
    private long lastSentMs = 0;
    private long lastDirectionChangeMs = 0;
    private long lastHeartbeatMs = 0;
    private long lastPlanMs = 0;
    private long lastCacheRefreshMs = 0;
    private PlanProvider.CurrentPlan plan;
    private Control.DeviationTracker deviation;
    private long setpointSinceMs = 0;
    private boolean watchdogPaused = false;
    private long lastP1OkMs = 0;
    private long lastZendureOkMs = 0;
    private String statusText = "starten…";
    // Regellog (v10): schrijven op eigen thread, mag lus nooit vertragen.
    private Regellog.Writer regellogWriter;
    private ExecutorService regellogExec;

    public static void start(Context ctx, String reason) {
        Intent i = new Intent(ctx, ControlService.class);
        i.putExtra(EXTRA_REASON, reason);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    public static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, ControlService.class));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        AppLog.installCrashHandler(this);
        prefs = AppLog.prefs(this);
        regellogWriter = new Regellog.Writer(getFilesDir());
        regellogExec = Executors.newSingleThreadExecutor();
        createChannel();
        startForeground(NOTIF_ID, buildNotification("Aansturing starten…"));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String reason = intent == null ? null : intent.getStringExtra(EXTRA_REASON);
        if (reason == null)
            reason = "watchdog/herstart (Android heeft de service herstart)";
        if (!running) {
            running = true;
            final String r = reason;
            thread = new Thread(new Runnable() {
                public void run() { loop(r); }
            }, "zendure-aansturing");
            thread.start();
        } else {
            AppLog.appendEvent(this, "INFO", "startcommando terwijl al actief: " + reason);
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        // Veilig afsluiten: 0 W sturen (kort, op deze thread mag netwerk
        // niet op de main thread — daarom een losse thread met join).
        Thread t = new Thread(new Runnable() {
            public void run() {
                try { sendSetpoint(0, "service stoppen"); }
                catch (Exception ignored) { }
            }
        }, "zendure-stop-0w");
        t.start();
        try { t.join(6000); } catch (InterruptedException ignored) { }
        if (regellogExec != null) {
            final Regellog.Writer w = regellogWriter;
            regellogExec.execute(new Runnable() {
                public void run() { if (w != null) w.closeQuiet(); }
            });
            regellogExec.shutdown();
        }
        prefs.edit().putBoolean("service_running", false).apply();
        AppLog.clearHeartbeat(this);
        AppLog.appendEvent(this, "STOP", "aansturing gestopt, 0 W gestuurd");
        super.onDestroy();
    }

    // ---------------- Hoofdlus ----------------

    private void loop(String startReason) {
        long now = System.currentTimeMillis();
        long gap = OutageLog.outageGapMs(now, AppLog.lastHeartbeatMs(this));
        if (gap > 0)
            AppLog.appendEvent(this, "OUTAGE", String.valueOf(gap));
        AppLog.appendEvent(this, "START", startReason
                + (gap > 0 ? " (uitval van " + OutageLog.fmtDuration(gap)
                        + " gedetecteerd)" : ""));
        prefs.edit().putBoolean("service_running", true).apply();
        AppLog.heartbeat(this);
        lastHeartbeatMs = now;
        deviation = new Control.DeviationTracker();

        // Eerste actie na elke start: 0 W, vóór er iets anders gebeurt.
        try {
            ensureSn();
            sendSetpoint(0, "eerste actie na start");
            AppLog.appendEvent(this, "INFO", "0 W gestuurd na start");
        } catch (Exception e) {
            AppLog.appendEvent(this, "INFO",
                    "0 W na start mislukt: " + e.getMessage());
        }
        sendDeviceLimitsIfChanged(true);

        while (running) {
            try {
                cycle();
            } catch (Exception e) {
                AppLog.appendEvent(this, "INFO", "regellus-fout: " + e.getMessage());
            }
            sleepQuiet(LOOP_MS);
        }
    }

    private void cycle() throws Exception {
        long now = System.currentTimeMillis();
        if (now - lastHeartbeatMs >= HEARTBEAT_MS) {
            AppLog.heartbeat(this);
            lastHeartbeatMs = now;
            updateNotification();
        }
        if (now - lastCacheRefreshMs >= CACHE_REFRESH_MS) {
            lastCacheRefreshMs = now;
            String s = PlanProvider.refreshCaches(prefs);
            AppLog.appendEvent(this, "INFO", "caches: " + s);
            lastPlanMs = 0; // plan opnieuw rekenen met verse caches
        }
        sendDeviceLimitsIfChanged(false);

        // Metingen
        double p1NetW = Double.NaN;
        String p1Ip = prefs.getString("p1_ip", "").trim();
        if (!p1Ip.isEmpty()) {
            try {
                Http.Resp r = Http.get(P1.url(p1Ip), null);
                P1 p = P1.parse(r.body);
                if (!Double.isNaN(p.activePowerW)) {
                    p1NetW = p.activePowerW;
                    lastP1OkMs = now;
                }
            } catch (Exception ignored) { }
        } else {
            lastP1OkMs = now; // geen P1 ingesteld: plan zonder feedback
        }

        Zendure z = null;
        try {
            z = readZendure();
            lastZendureOkMs = now;
        } catch (Exception ignored) { }

        // Watchdog: verouderde data = 0 W en pauzeren.
        boolean stale = Control.shouldStopForStaleData(now, lastP1OkMs)
                || Control.shouldStopForStaleData(now, lastZendureOkMs);
        if (stale) {
            if (!watchdogPaused) {
                watchdogPaused = true;
                AppLog.appendEvent(this, "INFO",
                        "watchdog: data te oud (P1 of Zendure onbereikbaar), 0 W en pauze");
                try { sendSetpoint(0, "watchdog verouderde data"); }
                catch (Exception ignored) { }
                currentSetpointW = 0;
                statusText = "gepauzeerd: P1/Zendure onbereikbaar";
                updateNotification();
            }
            logCycle(now, false, p1NetW, z, 0);
            return;
        }
        if (watchdogPaused) {
            watchdogPaused = false;
            AppLog.appendEvent(this, "INFO", "watchdog: data terug, aansturing hervat");
            deviation = new Control.DeviationTracker();
        }
        if (z == null) return;

        // Plan (periodiek herrekenen met gemeten SOC)
        if (plan == null || now - lastPlanMs >= PLAN_RECOMPUTE_MS) {
            plan = PlanProvider.currentPlan(prefs, z.socPercent);
            lastPlanMs = now;
        }

        Regulator.Mode mode = Regulator.modeFromString(
                prefs.getString("control_mode", "AUTO"));
        Regulator.Input in = new Regulator.Input();
        in.mode = mode;
        in.socPercent = z.socPercent;
        in.minSocPercent = clamp(PlanProvider.prefDouble(prefs, "min_soc", 10), 0, 100);
        in.maxSocPercent = clamp(PlanProvider.prefDouble(prefs, "max_soc", 95), 0, 100);
        in.manualPowerW = (int) clamp(
                PlanProvider.prefDouble(prefs, "manual_power_w", 800), 0, 800);
        in.planChargeGridW = plan.chargeGridW;
        in.planChargeSolarW = plan.chargeSolarW;
        in.planDischargeW = plan.dischargeW;
        in.p1NetW = p1NetW;
        in.batteryNetW = Double.isNaN(z.netPowerW()) ? 0 : z.netPowerW();
        in.previousSetpointW = currentSetpointW;
        in.lastDirectionChangeMs = lastDirectionChangeMs;
        in.nowMs = now;
        Regulator.Result res = Regulator.compute(in);

        if (res.goalReached) {
            prefs.edit().putString("control_mode", "AUTO").apply();
            AppLog.appendEvent(this, "INFO", "handmatig doel bereikt ("
                    + res.reason + ", SOC " + fmtSoc(z.socPercent)
                    + "), terug naar automatische aansturing");
            mode = Regulator.Mode.AUTO;
            in.mode = mode;
            res = Regulator.compute(in);
        }

        int target = res.setpointW;
        boolean changed = Math.abs(target - currentSetpointW) > Regulator.DEADBAND_W
                || (target == 0 && currentSetpointW != 0);
        boolean refreshDue = now - lastSentMs >= REFRESH_SETPOINT_MS;
        if (changed || refreshDue) {
            if (changed && target != 0 && currentSetpointW != 0
                    && Math.signum(target) != Math.signum(currentSetpointW))
                lastDirectionChangeMs = now;
            sendSetpoint(target, res.reason);
            if (target != currentSetpointW) {
                setpointSinceMs = now;
                deviation = new Control.DeviationTracker();
            }
            currentSetpointW = target;
            lastSentMs = now;
        }

        // Afwijkingsdetectie: pas meten als het setpoint even staat.
        if (now - setpointSinceMs >= 30000 && deviation != null) {
            boolean structural = deviation.addSample(
                    currentSetpointW, z.netPowerW());
            if (structural) {
                AppLog.appendEvent(this, "INFO",
                        "STRUCTURELE AFWIJKING: " + deviation.lastReason()
                                + " — mogelijk stuurt HEMS/ZENKI weer mee. "
                                + "Aansturing gestopt, 0 W gestuurd.");
                prefs.edit().putBoolean("control_enabled", false).apply();
                try { sendSetpoint(0, "afwijkingsdetectie"); }
                catch (Exception ignored) { }
                currentSetpointW = 0;
                statusText = "gestopt: afwijking (HEMS aan?)";
                updateNotification();
                running = false;
                stopSelf();
                return;
            }
        }

        logCycle(now, true, p1NetW, z, currentSetpointW);
        statusText = Regulator.modeLabel(mode) + " · setpoint "
                + currentSetpointW + " W · SOC " + fmtSoc(z.socPercent)
                + " · " + res.reason;
        prefs.edit().putString("control_status", statusText)
                .putInt("control_setpoint_w", currentSetpointW).apply();
    }

    // ---------------- Regellog (v10, alleen meten) ----------------

    private void logCycle(long now, boolean active, double p1NetW,
                          Zendure z, int setpointW) {
        try {
            final Regellog.Row r = new Regellog.Row();
            r.tsMs = now;
            r.mode = prefs.getString("control_mode", "AUTO");
            r.active = active;
            r.p1NetW = p1NetW;
            r.setpointW = setpointW;
            if (z != null) {
                r.batteryW = z.netPowerW();
                r.socPct = z.socPercent;
            }
            final double zendureSolarW = z == null ? Double.NaN : z.solarInputW;
            final Regellog.Writer w = regellogWriter;
            if (w != null && regellogExec != null && !regellogExec.isShutdown())
                regellogExec.execute(new Runnable() {
                    public void run() {
                        // Zonmeter-uitlezing op deze thread: een trage of
                        // dode meter mag de regellus nooit vertragen.
                        double solar = readSolarMeterW();
                        if (!Double.isNaN(solar)) {
                            r.solarW = solar;
                            r.solarSource = "meter";
                        } else if (!Double.isNaN(zendureSolarW)) {
                            r.solarW = zendureSolarW;
                            r.solarSource = "zendure";
                        }
                        w.append(r);
                    }
                });
        } catch (Exception ignored) { }
    }

    /** Zonproductie W via HomeWizard-zonmeter; NaN als niet ingesteld/
     *  onbereikbaar. Meter meldt teruglevering negatief, dus productie
     *  = -active_power_w. Alleen voor het regellog, niet voor regeling. */
    private double readSolarMeterW() {
        String ip = prefs.getString("solar_meter_ip", "").trim();
        if (ip.isEmpty()) return Double.NaN;
        try {
            Http.Resp resp = Http.get(P1.url(ip), null);
            P1 m = P1.parse(resp.body);
            return Double.isNaN(m.activePowerW) ? Double.NaN : -m.activePowerW;
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    // ---------------- Apparaat ----------------

    private String zendureIp() {
        return prefs.getString("zendure_ip", "").trim();
    }

    private String zendureSn() {
        String sn = prefs.getString("zendure_sn", "");
        return sn == null ? "" : sn.trim();
    }

    private Zendure readZendure() throws Exception {
        if (zendureIp().isEmpty()) throw new Exception("geen Zendure-IP ingesteld");
        Http.Resp r = Http.get(Zendure.url(zendureIp()), null);
        if (r.code >= 400) throw new Exception("HTTP " + r.code + " bij uitlezen");
        Zendure z = Zendure.parse(r.body);
        z.fetchedAtMs = System.currentTimeMillis();
        if (z.sn != null && !z.sn.equals(zendureSn()))
            prefs.edit().putString("zendure_sn", z.sn).apply();
        return z;
    }

    private void ensureSn() {
        if (!zendureSn().isEmpty() || zendureIp().isEmpty()) return;
        try { readZendure(); } catch (Exception ignored) { }
    }

    private void sendSetpoint(int watts, String why) throws Exception {
        if (zendureIp().isEmpty()) throw new Exception("geen Zendure-IP ingesteld");
        int w = Control.capWatts(watts);
        String json = Control.commandJson(zendureSn(), w);
        Http.Resp r = Http.postJson(Control.writeUrl(zendureIp()), json, null);
        if (r.code >= 400)
            throw new Exception("HTTP " + r.code + " bij schrijven (" + why + ")");
    }

    /**
     * minSoc/socSet op de accu zetten (persistent, smartMode=0). Alleen
     * bij start en als de instellingen gewijzigd zijn, tegen flash-slijtage.
     */
    private void sendDeviceLimitsIfChanged(boolean force) {
        double minSoc = clamp(PlanProvider.prefDouble(prefs, "min_soc", 10), 0, 100);
        double maxSoc = clamp(PlanProvider.prefDouble(prefs, "max_soc", 95), 0, 100);
        String key = Control.socTenths(minSoc) + "/" + Control.socTenths(maxSoc);
        if (!force && key.equals(prefs.getString("device_limits_sent", "")))
            return;
        if (zendureIp().isEmpty() || zendureSn().isEmpty()) return;
        try {
            String json = Control.limitsJson(zendureSn(), minSoc, maxSoc);
            Http.Resp r = Http.postJson(Control.writeUrl(zendureIp()), json, null);
            if (r.code < 400) {
                prefs.edit().putString("device_limits_sent", key).apply();
                AppLog.appendEvent(this, "INFO", String.format(Locale.ROOT,
                        "apparaatgrenzen gezet: minSoc=%d (%.0f%%), socSet=%d (%.0f%%)",
                        Control.socTenths(minSoc), minSoc,
                        Control.socTenths(maxSoc), maxSoc));
            } else {
                AppLog.appendEvent(this, "INFO",
                        "apparaatgrenzen zetten mislukt: HTTP " + r.code);
            }
        } catch (Exception e) {
            AppLog.appendEvent(this, "INFO",
                    "apparaatgrenzen zetten mislukt: " + e.getMessage());
        }
    }

    // ---------------- Notificatie ----------------

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "Accu-aansturing", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Status van de automatische accu-aansturing");
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle("Zendure aansturing")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification(statusText));
    }

    private String fmtSoc(double soc) {
        return Double.isNaN(soc) ? "?"
                : String.format(Locale.ROOT, "%.0f%%", soc);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
