package nl.daan.zendureplanner;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Regellog (v10): één CSV-regel per regellus (~10 s) tijdens actieve
 * aansturing, als nulmeting voor latere tuning. Verandert niets aan de
 * regeling zelf. Bestanden regellog-YYYY-MM-DD.csv in de app-bestandsmap,
 * rollend 7 dagen bewaard.
 *
 * Kolommen: timestamp_ms,datetime,mode,active,p1_net_w,solar_w,
 * solar_source,setpoint_w,battery_w,soc_pct
 * - p1_net_w: positief = afname van net, negatief = teruglevering.
 * - solar_w: productie in W (zonmeter: -active_power_w, want die meter
 *   meldt teruglevering negatief; kan 's nachts licht negatief zijn door
 *   standby-verbruik omvormer). Leeg als onbekend.
 * - solar_source: meter | zendure | none.
 * - setpoint_w / battery_w: positief = laden, negatief = ontladen.
 * - active: 1 = aansturing actief deze cyclus, 0 = watchdog-pauze.
 *   Samenvatting telt alleen active=1.
 */
public final class Regellog {
    private Regellog() { }

    public static final String HEADER =
            "timestamp_ms,datetime,mode,active,p1_net_w,solar_w,"
                    + "solar_source,setpoint_w,battery_w,soc_pct";
    public static final int KEEP_DAYS = 7;

    public static final class Row {
        public long tsMs;
        public String mode = "AUTO";
        public boolean active = true;
        public double p1NetW = Double.NaN;
        public double solarW = Double.NaN;
        public String solarSource = "none";
        public int setpointW;
        public double batteryW = Double.NaN;
        public double socPct = Double.NaN;
    }

    public static String fileNameFor(long tsMs) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        f.setTimeZone(DayUtil.TZ);
        return "regellog-" + f.format(new Date(tsMs)) + ".csv";
    }

    public static String formatRow(Row r) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT);
        f.setTimeZone(DayUtil.TZ);
        return String.format(Locale.ROOT, "%d,%s,%s,%d,%s,%s,%s,%d,%s,%s",
                r.tsMs, f.format(new Date(r.tsMs)),
                r.mode == null ? "AUTO" : r.mode, r.active ? 1 : 0,
                num(r.p1NetW), num(r.solarW),
                r.solarSource == null ? "none" : r.solarSource,
                r.setpointW, num(r.batteryW), num(r.socPct));
    }

    private static String num(double v) {
        return Double.isNaN(v) ? "" : String.format(Locale.ROOT, "%.0f", v);
    }

    public static Row parseRow(String line) {
        if (line == null || line.startsWith("timestamp_ms")) return null;
        String[] p = line.trim().split(",", -1);
        if (p.length < 10) return null;
        try {
            Row r = new Row();
            r.tsMs = Long.parseLong(p[0].trim());
            r.mode = p[2].trim();
            r.active = "1".equals(p[3].trim());
            r.p1NetW = parseNum(p[4]);
            r.solarW = parseNum(p[5]);
            r.solarSource = p[6].trim();
            r.setpointW = (int) Math.round(parseNum(p[7]));
            r.batteryW = parseNum(p[8]);
            r.socPct = parseNum(p[9]);
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    private static double parseNum(String s) {
        s = s.trim();
        if (s.isEmpty()) return Double.NaN;
        try { return Double.parseDouble(s); }
        catch (Exception e) { return Double.NaN; }
    }

    // ---------------- Samenvatting ----------------

    public static final class Summary {
        public int cycles;
        public double avgAbsNetW = Double.NaN;
        public double importWh;
        public double exportWh;
        public double pctWithin50 = Double.NaN;
        public double avgSocPct = Double.NaN;
    }

    /**
     * Samenvatting over [fromMs, toMs], alleen actieve cycli. Energie:
     * P1-netvermogen geïntegreerd over de tijd tot de volgende actieve
     * cyclus (max 60 s per stap, zodat gaten niet meetellen); laatste
     * cyclus telt 10 s. Import en export apart.
     */
    public static Summary summarize(List<Row> rows, long fromMs, long toMs) {
        List<Row> act = new ArrayList<Row>();
        for (Row r : rows)
            if (r.active && r.tsMs >= fromMs && r.tsMs <= toMs
                    && !Double.isNaN(r.p1NetW))
                act.add(r);
        Summary s = new Summary();
        s.cycles = act.size();
        if (act.isEmpty()) return s;
        double absSum = 0, socSum = 0;
        int socCount = 0, within = 0;
        for (int i = 0; i < act.size(); i++) {
            Row r = act.get(i);
            absSum += Math.abs(r.p1NetW);
            if (Math.abs(r.p1NetW) <= 50) within++;
            if (!Double.isNaN(r.socPct)) { socSum += r.socPct; socCount++; }
            long dtMs = (i + 1 < act.size())
                    ? act.get(i + 1).tsMs - r.tsMs : 10000;
            if (dtMs < 0) dtMs = 0;
            if (dtMs > 60000) dtMs = 60000;
            double wh = r.p1NetW * dtMs / 3600000.0;
            if (wh >= 0) s.importWh += wh; else s.exportWh += -wh;
        }
        s.avgAbsNetW = absSum / act.size();
        s.pctWithin50 = 100.0 * within / act.size();
        if (socCount > 0) s.avgSocPct = socSum / socCount;
        return s;
    }

    // ---------------- Bestanden ----------------

    /** Bestandsnaam is een regellog ouder dan KEEP_DAYS dagen? */
    public static boolean isExpiredFile(String name, long nowMs) {
        if (name == null || !name.startsWith("regellog-")
                || !name.endsWith(".csv")) return false;
        String date = name.substring(9, name.length() - 4);
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
            f.setTimeZone(DayUtil.TZ);
            Date d = f.parse(date);
            if (d == null) return false;
            Calendar cutoff = Calendar.getInstance(DayUtil.TZ);
            cutoff.setTimeInMillis(nowMs);
            cutoff.add(Calendar.DAY_OF_YEAR, -(KEEP_DAYS - 1));
            cutoff.set(Calendar.HOUR_OF_DAY, 0);
            cutoff.set(Calendar.MINUTE, 0);
            cutoff.set(Calendar.SECOND, 0);
            cutoff.set(Calendar.MILLISECOND, 0);
            return d.getTime() < cutoff.getTimeInMillis();
        } catch (Exception e) {
            return false;
        }
    }

    public static void cleanupOld(File dir, long nowMs) {
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return;
        for (File f : files)
            if (isExpiredFile(f.getName(), nowMs)) {
                try { f.delete(); } catch (Exception ignored) { }
            }
    }

    public static List<Row> readRows(File dir, long fromMs, long toMs) {
        List<Row> out = new ArrayList<Row>();
        if (dir == null) return out;
        // Vandaag + gisteren volstaat voor 24u; loop toch alle bestanden
        // in het venster af op datum.
        for (long t = fromMs; t <= toMs; t += 12L * 3600000) {
            File f = new File(dir, fileNameFor(t));
            if (!f.exists()) continue;
            BufferedReader br = null;
            try {
                br = new BufferedReader(new FileReader(f));
                String line;
                while ((line = br.readLine()) != null) {
                    Row r = parseRow(line);
                    if (r != null && r.tsMs >= fromMs && r.tsMs <= toMs)
                        out.add(r);
                }
            } catch (IOException ignored) {
            } finally {
                if (br != null) try { br.close(); } catch (IOException ignored) { }
            }
        }
        // Dedupe op timestamp (12u-stap kan zelfde bestand dubbel lezen
        // is voorkomen doordat from..to max ~24u is; sorteer voor zekerheid)
        java.util.Collections.sort(out, new java.util.Comparator<Row>() {
            public int compare(Row a, Row b) {
                return a.tsMs < b.tsMs ? -1 : (a.tsMs == b.tsMs ? 0 : 1);
            }
        });
        List<Row> dedup = new ArrayList<Row>();
        long prev = Long.MIN_VALUE;
        for (Row r : out) {
            if (r.tsMs != prev) dedup.add(r);
            prev = r.tsMs;
        }
        return dedup;
    }

    /**
     * Gebufferde schrijver, bedoeld voor een eigen thread. Flush elke
     * 6 regels (~60 s) en bij close()/flush(). Fouten worden geslikt:
     * loggen mag de aansturing nooit breken.
     */
    public static final class Writer {
        private final File dir;
        private BufferedWriter out;
        private String currentFile;
        private int sinceFlush;

        public Writer(File dir) { this.dir = dir; }

        public synchronized void append(Row r) {
            try {
                String name = fileNameFor(r.tsMs);
                if (!name.equals(currentFile)) {
                    closeQuiet();
                    if (!dir.exists()) dir.mkdirs();
                    File f = new File(dir, name);
                    boolean fresh = !f.exists() || f.length() == 0;
                    out = new BufferedWriter(new FileWriter(f, true));
                    if (fresh) { out.write(HEADER); out.newLine(); }
                    currentFile = name;
                    cleanupOld(dir, r.tsMs);
                }
                out.write(formatRow(r));
                out.newLine();
                if (++sinceFlush >= 6) flushQuiet();
            } catch (Exception ignored) {
                closeQuiet();
                currentFile = null;
            }
        }

        public synchronized void flushQuiet() {
            try { if (out != null) out.flush(); } catch (Exception ignored) { }
            sinceFlush = 0;
        }

        public synchronized void closeQuiet() {
            try { if (out != null) { out.flush(); out.close(); } }
            catch (Exception ignored) { }
            out = null;
        }
    }
}
