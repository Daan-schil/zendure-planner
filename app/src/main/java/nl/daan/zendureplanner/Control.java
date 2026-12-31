package nl.daan.zendureplanner;

import org.json.JSONObject;

import java.util.Locale;

/**
 * Sturing (v8: handmatige tests; v9: automatische aansturing via
 * ControlService + Regulator). Live bewezen op Daans SolarFlow 2400 AC+
 * op 31 dec 2026: schrijven werkt (HTTP 200), laden stabiel, setpoint
 * vervalt niet binnen 10 minuten zonder verversing, HEMS aan betekent
 * commando's worden genegeerd.
 *
 * Commandoformaat uit eerder onderzoek (officiële zenSDK + community):
 * POST http://<ip>/properties/write met
 * {"sn":"<serienummer>","properties":{...}}.
 * Laden:    {"smartMode":1,"acMode":1,"outputLimit":0,"inputLimit":<W>}
 * Ontladen: {"smartMode":1,"acMode":2,"inputLimit":0,"outputLimit":<W>}
 * Idle/0W:  {"smartMode":1,"acMode":2,"inputLimit":0,"outputLimit":0}
 * smartMode:1 houdt setpoints in RAM i.p.v. flash.
 *
 * Tekenconventie in deze klasse: positief vermogen = laden, negatief =
 * ontladen, 0 = idle. Zelfde conventie als Zendure.netPowerW().
 */
public class Control {
    /** Harde cap voor alle sturing (accu kan max 800 W laden/ontladen). */
    public static final int MAX_W = 800;
    /** @deprecated v8-testcap; alleen nog voor oude tests. */
    public static final int MAX_TEST_W = MAX_W;
    /** Data ouder dan dit tijdens sturing = stoppen en 0 W sturen. */
    public static final long STALE_LIMIT_MS = 30000;
    /** Setpoint verversen tijdens tests (behalve vervaltest). */
    public static final long REFRESH_MS = 10000;

    public static int capWatts(int watts) {
        if (watts > MAX_W) return MAX_W;
        if (watts < -MAX_W) return -MAX_W;
        return watts;
    }

    /**
     * SOC-grenzen op het apparaat zelf zetten: minSoc/socSet in tienden
     * van een procent (100 = 10%, 1000 = 100%; schaal uit open-source
     * bronnen, zie Zendure.java). smartMode=0 zodat de grenzen persistent
     * zijn (flash) en ook gelden als de telefoon uitvalt; daarom alleen
     * sturen bij start en bij wijziging van instellingen, niet per cyclus.
     */
    public static int socTenths(double percent) {
        double p = Math.max(0, Math.min(100, percent));
        return (int) Math.round(p * 10.0);
    }

    public static String limitsJson(String sn, double minSocPercent,
                                    double maxSocPercent) throws Exception {
        JSONObject props = new JSONObject();
        props.put("smartMode", 0);
        props.put("minSoc", socTenths(minSocPercent));
        props.put("socSet", socTenths(maxSocPercent));
        JSONObject root = new JSONObject();
        root.put("sn", sn == null ? "" : sn.trim());
        root.put("properties", props);
        return root.toString();
    }

    public static String writeUrl(String ip) {
        String host = ip.trim();
        if (host.startsWith("http://")) host = host.substring(7);
        if (host.startsWith("https://")) host = host.substring(8);
        while (host.endsWith("/")) host = host.substring(0, host.length() - 1);
        return "http://" + host + "/properties/write";
    }

    /**
     * Bouwt het JSON-commando. watts > 0 laden, < 0 ontladen, 0 idle.
     * Altijd geklemd op MAX_W, ook als de aanroeper meer vraagt.
     */
    public static String commandJson(String sn, int watts) throws Exception {
        int w = capWatts(watts);
        JSONObject props = new JSONObject();
        props.put("smartMode", 1);
        if (w > 0) {
            props.put("acMode", 1);
            props.put("outputLimit", 0);
            props.put("inputLimit", w);
        } else if (w < 0) {
            props.put("acMode", 2);
            props.put("inputLimit", 0);
            props.put("outputLimit", -w);
        } else {
            props.put("acMode", 2);
            props.put("inputLimit", 0);
            props.put("outputLimit", 0);
        }
        JSONObject root = new JSONObject();
        root.put("sn", sn == null ? "" : sn.trim());
        root.put("properties", props);
        return root.toString();
    }

    /** Vol-test alleen zinvol en veilig als de accu bijna vol is. */
    public static boolean fullTestAllowed(double socPercent) {
        return !Double.isNaN(socPercent) && socPercent > 90.0;
    }

    /** Leeg-test alleen zinvol bij lage SOC. */
    public static boolean emptyTestAllowed(double socPercent) {
        return !Double.isNaN(socPercent) && socPercent < 20.0;
    }

    /** Beslissing verouderde data: stoppen als meting te oud is. */
    public static boolean shouldStopForStaleData(long nowMs, long lastDataMs) {
        if (lastDataMs <= 0) return true;
        return nowMs - lastDataMs > STALE_LIMIT_MS;
    }

    /**
     * Afwijkingsdetectie (tweede controller?): vergelijkt continu het
     * gestuurde vermogen met het gemeten netto accuvermogen. Eén afwijkende
     * meting is ruis/opstarten; pas structureel afwijken telt.
     *
     * Afwijking per meting (na een opstart-gratieperiode die de aanroeper
     * regelt door pas na ~10 s te voeden):
     * - commando 0 W maar |gemeten| > 60 W: iets anders stuurt.
     * - commando laden/ontladen maar gemeten teken tegengesteld en
     *   |gemeten| > 40 W: iets anders stuurt de andere kant op.
     * - |gemeten - commando| > max(90 W, 90% van |commando|): accu doet
     *   structureel iets heel anders dan gevraagd (bijv. 100 W gevraagd,
     *   0 W gemeten = commando komt niet aan of wordt overruled;
     *   100 W gevraagd, 500 W gemeten = andere controller).
     * Let op: minder laden dan gevraagd kan ook legitiem zijn (accu vol,
     * BMS knijpt af). Daarom telt dit als waarschuwing, niet als bewijs.
     */
    public static class DeviationTracker {
        public static final int CONSECUTIVE_NEEDED = 3;
        private int consecutive = 0;
        private int samples = 0;
        private int deviating = 0;
        private String lastReason = "";

        /** Voer een meting in; geeft true als structurele afwijking. */
        public boolean addSample(int commandedW, double measuredNetW) {
            if (Double.isNaN(measuredNetW)) return isStructural();
            samples++;
            String reason = deviationReason(commandedW, measuredNetW);
            if (reason != null) {
                consecutive++;
                deviating++;
                lastReason = reason;
            } else {
                consecutive = 0;
            }
            return isStructural();
        }

        public boolean isStructural() {
            return consecutive >= CONSECUTIVE_NEEDED;
        }

        public int samples() { return samples; }
        public int deviatingSamples() { return deviating; }
        public String lastReason() { return lastReason; }

        public static String deviationReason(int commandedW, double measuredNetW) {
            if (Double.isNaN(measuredNetW)) return null;
            if (commandedW == 0) {
                if (Math.abs(measuredNetW) > 60)
                    return String.format(Locale.ROOT,
                            "commando 0 W maar gemeten %.0f W", measuredNetW);
                return null;
            }
            if ((commandedW > 0 && measuredNetW < -40)
                    || (commandedW < 0 && measuredNetW > 40))
                return String.format(Locale.ROOT,
                        "commando %+d W maar gemeten %.0f W (tegengestelde richting)",
                        commandedW, measuredNetW);
            double tolerance = Math.max(90.0, 0.9 * Math.abs(commandedW));
            if (Math.abs(measuredNetW - commandedW) > tolerance)
                return String.format(Locale.ROOT,
                        "commando %+d W maar gemeten %.0f W",
                        commandedW, measuredNetW);
            return null;
        }
    }

    /**
     * Vervalmeting: na één laadcommando stoppen met verversen en meten
     * hoe lang de accu het setpoint vasthoudt. Vervallen = eerst echt
     * laden gezien (> 50 W), daarna twee opeenvolgende metingen onder
     * 20 W. Zo telt een accu die nooit begon niet als "direct vervallen".
     */
    public static class DecayTracker {
        private final long startMs;
        private boolean sawCharging = false;
        private int lowStreak = 0;
        private long decayedAtMs = -1;
        private double peakW = 0;

        public DecayTracker(long startMs) { this.startMs = startMs; }

        /** Voer een meting in; geeft true zodra verval is vastgesteld. */
        public boolean addSample(long nowMs, double measuredNetW) {
            if (decayedAtMs >= 0) return true;
            if (Double.isNaN(measuredNetW)) return false;
            if (measuredNetW > peakW) peakW = measuredNetW;
            if (measuredNetW > 50) {
                sawCharging = true;
                lowStreak = 0;
            } else if (sawCharging && measuredNetW < 20) {
                lowStreak++;
                if (lowStreak >= 2) decayedAtMs = nowMs;
            } else {
                lowStreak = 0;
            }
            return decayedAtMs >= 0;
        }

        public boolean sawCharging() { return sawCharging; }
        public boolean decayed() { return decayedAtMs >= 0; }
        public double peakW() { return peakW; }

        /** Seconden tussen commando en verval, of -1 als nog niet vervallen. */
        public long decaySeconds() {
            if (decayedAtMs < 0) return -1;
            return (decayedAtMs - startMs) / 1000L;
        }
    }
}
