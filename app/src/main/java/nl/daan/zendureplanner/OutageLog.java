package nl.daan.zendureplanner;

import java.util.ArrayList;
import java.util.List;

/**
 * Uitvallog-logica (v9), puur en unit-testbaar. Gebeurtenissen worden als
 * regels "epochMs|TYPE|detail" bewaard (detail zonder '|' en zonder
 * newline). Types: START (detail = startreden), CRASH, OUTAGE
 * (detail = duur in ms), STOP, INFO.
 *
 * De hartslag zelf (elke minuut een tijdstempel in SharedPreferences)
 * en het bestandsschrijven zitten in AppLog/ControlService; hier alleen
 * het herkennen van een gat en het tellen over 7/30 dagen.
 */
public class OutageLog {
    /** Hartslag elke minuut; gat groter dan dit = uitval. */
    public static final long GAP_LIMIT_MS = 2 * 60000L;
    public static final long DAY_MS = 24 * 3600000L;

    public static class Event {
        public long tsMs;
        public String type;
        public String detail;
        public Event(long tsMs, String type, String detail) {
            this.tsMs = tsMs;
            this.type = type;
            this.detail = detail == null ? "" : detail;
        }
    }

    public static String format(Event e) {
        String d = e.detail.replace('|', '/').replace('\n', ' ').replace('\r', ' ');
        return e.tsMs + "|" + e.type + "|" + d;
    }

    public static List<Event> parse(String text) {
        List<Event> out = new ArrayList<>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            String[] parts = line.split("\\|", 3);
            if (parts.length < 2) continue;
            try {
                long ts = Long.parseLong(parts[0].trim());
                out.add(new Event(ts, parts[1].trim(),
                        parts.length > 2 ? parts[2] : ""));
            } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    /**
     * Uitvalduur in ms als de laatste hartslag te oud is, anders 0.
     * lastHeartbeatMs <= 0 betekent: nog nooit gedraaid, geen uitval.
     */
    public static long outageGapMs(long nowMs, long lastHeartbeatMs) {
        if (lastHeartbeatMs <= 0) return 0;
        long gap = nowMs - lastHeartbeatMs;
        return gap > GAP_LIMIT_MS ? gap : 0;
    }

    public static class Counters {
        public int starts;
        public int crashes;
        public int restarts;      // starts die geen handmatige start waren
        public long outageMs;     // totale uitvaltijd in het venster
    }

    /** Telt gebeurtenissen in [nowMs - windowDays, nowMs]. */
    public static Counters counters(List<Event> events, long nowMs, int windowDays) {
        Counters c = new Counters();
        long from = nowMs - windowDays * DAY_MS;
        for (Event e : events) {
            if (e.tsMs < from || e.tsMs > nowMs) continue;
            if ("START".equals(e.type)) {
                c.starts++;
                if (!e.detail.startsWith("handmatig")) c.restarts++;
            } else if ("CRASH".equals(e.type)) {
                c.crashes++;
            } else if ("OUTAGE".equals(e.type)) {
                try { c.outageMs += Long.parseLong(e.detail.trim()); }
                catch (NumberFormatException ignored) { }
            }
        }
        return c;
    }

    /** Laatste n gebeurtenissen, nieuwste eerst. */
    public static List<Event> last(List<Event> events, int n) {
        List<Event> out = new ArrayList<>();
        for (int i = events.size() - 1; i >= 0 && out.size() < n; i--)
            out.add(events.get(i));
        return out;
    }

    public static String fmtDuration(long ms) {
        long s = ms / 1000;
        if (s < 60) return s + " s";
        long m = s / 60;
        if (m < 60) return m + " min";
        long h = m / 60;
        if (h < 48) return h + " u " + (m % 60) + " min";
        return (h / 24) + " d " + (h % 24) + " u";
    }
}
