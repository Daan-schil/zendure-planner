package nl.daan.zendureplanner;

import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Werkelijke (gemeten) kwartierwaarden, lokaal gelogd zolang de app open is.
 *
 * Per kwartier worden metingen gemiddeld (lopend gemiddelde per metriek,
 * eigen teller per metriek omdat Zendure en P1 op andere momenten pollen).
 * Metrieken: SOC %, netto accuvermogen W (+ laden / - ontladen),
 * zonneopbrengst W (Zendure solarInputPower), netvermogen W (P1
 * active_power_w, + afname / - teruglevering) en zonneopbrengst W van de
 * HomeWizard zonne-meter (Wi-Fi kWh-meter op de panelengroep,
 * active_power_w, + = opbrengst; v5, heeft voorrang op solarInputPower).
 *
 * Opslag: één string in SharedPreferences ("actuals_v1"), regels
 * epochMin;soc;nSoc;battW;nBatt;solarW;nSolar;gridW;nGrid (leeg = onbekend).
 * Ouder dan 7 dagen wordt opgeruimd. Kwartieren zonder meting blijven leeg
 * (NaN) — er wordt niets geïnterpoleerd.
 */
public class Actuals {
    public static final int SOC = 0, BATT = 1, SOLAR = 2, GRID = 3, SOLAR_METER = 4;
    private static final int METRICS = 5;
    public static final long KEEP_MS = 7L * 24 * 3600000L;

    // epochMin (kwartierstart) -> [som, aantal] per metriek
    private final TreeMap<Long, double[][]> data = new TreeMap<>();

    public void record(long epochMs, int metric, double value) {
        if (Double.isNaN(value)) return;
        long q = DayUtil.quarterStartEpochMin(epochMs);
        double[][] cell = data.get(q);
        if (cell == null) {
            cell = new double[METRICS][2];
            data.put(q, cell);
        }
        cell[metric][0] += value;
        cell[metric][1] += 1;
        prune(epochMs);
    }

    public void recordZendure(long epochMs, double socPct, double battNetW, double solarW) {
        record(epochMs, SOC, socPct);
        record(epochMs, BATT, battNetW);
        record(epochMs, SOLAR, solarW);
    }

    public void recordGrid(long epochMs, double gridW) {
        record(epochMs, GRID, gridW);
    }

    /** HomeWizard zonne-meter: active_power_w, positief = opbrengst. */
    public void recordSolarMeter(long epochMs, double solarW) {
        record(epochMs, SOLAR_METER, solarW);
    }

    /** Verwijder kwartieren ouder dan 7 dagen. */
    public void prune(long nowMs) {
        long cutoff = DayUtil.quarterStartEpochMin(nowMs - KEEP_MS);
        while (!data.isEmpty() && data.firstKey() < cutoff) data.pollFirstEntry();
    }

    public int size() { return data.size(); }

    /** Gemiddelde van een metriek in een kwartier, of NaN als niet gemeten. */
    public double valueAt(long quarterEpochMin, int metric) {
        double[][] cell = data.get(quarterEpochMin);
        if (cell == null || cell[metric][1] == 0) return Double.NaN;
        return cell[metric][0] / cell[metric][1];
    }

    /** Reeks voor een kalenderdag; NaN waar niets gemeten is. */
    public double[] seriesForDay(long dayStartEpochMin, int metric) {
        int n = DayUtil.quartersInDay(dayStartEpochMin);
        double[] out = new double[n];
        for (int i = 0; i < n; i++)
            out[i] = valueAt(dayStartEpochMin + i * 15L, metric);
        return out;
    }

    /**
     * Werkelijk huisverbruik per kwartier, alleen waar alle drie de metingen
     * er zijn: verbruik = netafname + zon - netto acculading
     * (laden telt als verbruik van het net, ontladen dekt verbruik).
     * Anders NaN — niet verzinnen.
     */
    public double[] loadSeriesForDay(long dayStartEpochMin) {
        int n = DayUtil.quartersInDay(dayStartEpochMin);
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            long q = dayStartEpochMin + i * 15L;
            double grid = valueAt(q, GRID), solar = bestSolarAt(q, zendureSolarMeasuredOnDay(dayStartEpochMin)),
                    batt = valueAt(q, BATT);
            out[i] = (Double.isNaN(grid) || Double.isNaN(solar) || Double.isNaN(batt))
                    ? Double.NaN : Math.max(0, grid + solar - batt);
        }
        return out;
    }

    /**
     * Wordt zonneopbrengst deze dag echt gemeten? Alleen als
     * solarInputPower ergens plausibel > 0 is (panelen DC op de Zendure).
     * Bij AC-koppeling is dat veld 0/afwezig: dat is "niet gemeten", geen
     * echte nul-opbrengst. P1 meet alleen netto netvermogen, geen zon apart.
     */
    public boolean solarMeasuredOnDay(long dayStartEpochMin) {
        return solarMeterMeasuredOnDay(dayStartEpochMin)
                || zendureSolarMeasuredOnDay(dayStartEpochMin);
    }

    /** Zonne-meter heeft die dag echt gemeten (ook 0 W 's avonds telt). */
    public boolean solarMeterMeasuredOnDay(long dayStartEpochMin) {
        int n = DayUtil.quartersInDay(dayStartEpochMin);
        for (int i = 0; i < n; i++)
            if (!Double.isNaN(valueAt(dayStartEpochMin + i * 15L, SOLAR_METER)))
                return true;
        return false;
    }

    public boolean zendureSolarMeasuredOnDay(long dayStartEpochMin) {
        int n = DayUtil.quartersInDay(dayStartEpochMin);
        for (int i = 0; i < n; i++) {
            double s = valueAt(dayStartEpochMin + i * 15L, SOLAR);
            if (!Double.isNaN(s) && s > 10) return true;
        }
        return false;
    }

    /**
     * Beste gemeten zonneopbrengst in een kwartier: zonne-meter heeft
     * voorrang boven Zendure solarInputPower. Negatieve ruis (omvormer
     * verbruikt 's nachts een paar W) wordt op 0 geklemd in de weergave;
     * de ruwe meting blijft gelogd. NaN als niets gemeten.
     */
    public double bestSolarAt(long quarterEpochMin, boolean zendureSolarMeasured) {
        double m = valueAt(quarterEpochMin, SOLAR_METER);
        if (!Double.isNaN(m)) return Math.max(0, m);
        if (!zendureSolarMeasured) return Double.NaN;
        double z = valueAt(quarterEpochMin, SOLAR);
        return Double.isNaN(z) ? Double.NaN : Math.max(0, z);
    }

    /** Zon-werkelijk-reeks (zonne-meter eerst), NaN waar niet gemeten. */
    public double[] bestSolarSeriesForDay(long dayStartEpochMin) {
        int n = DayUtil.quartersInDay(dayStartEpochMin);
        double[] out = new double[n];
        boolean zm = zendureSolarMeasuredOnDay(dayStartEpochMin);
        for (int i = 0; i < n; i++)
            out[i] = bestSolarAt(dayStartEpochMin + i * 15L, zm);
        return out;
    }

    /**
     * Afgeleid netto verbruik per kwartier als zon niet apart gemeten wordt:
     * verbruik - zon = netvermogen - netto acculading. Kan negatief zijn
     * (zonne-overschot). Alleen waar P1 én accu gemeten zijn, anders NaN.
     */
    public double[] netLoadSeriesForDay(long dayStartEpochMin) {
        int n = DayUtil.quartersInDay(dayStartEpochMin);
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            long q = dayStartEpochMin + i * 15L;
            double grid = valueAt(q, GRID), batt = valueAt(q, BATT);
            out[i] = (Double.isNaN(grid) || Double.isNaN(batt))
                    ? Double.NaN : grid - batt;
        }
        return out;
    }

    public boolean hasAnyForDay(long dayStartEpochMin) {
        int n = DayUtil.quartersInDay(dayStartEpochMin);
        for (int i = 0; i < n; i++)
            if (data.containsKey(dayStartEpochMin + i * 15L)) return true;
        return false;
    }

    /** Eerste gelogde kwartier van de dag (epochMin), of -1. */
    public long firstQuarterForDay(long dayStartEpochMin) {
        int n = DayUtil.quartersInDay(dayStartEpochMin);
        for (int i = 0; i < n; i++) {
            long q = dayStartEpochMin + i * 15L;
            if (data.containsKey(q)) return q;
        }
        return -1;
    }

    public String serialize() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Long, double[][]> e : data.entrySet()) {
            sb.append(e.getKey());
            for (int m = 0; m < METRICS; m++) {
                sb.append(';');
                if (e.getValue()[m][1] > 0)
                    sb.append(String.format(Locale.ROOT, "%.2f", e.getValue()[m][0]))
                      .append(';').append((int) e.getValue()[m][1]);
                else sb.append(';');
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    public static Actuals parse(String s) {
        Actuals a = new Actuals();
        if (s == null || s.isEmpty()) return a;
        for (String line : s.split("\n")) {
            String[] f = line.split(";", -1);
            if (f.length < 1 + 4 * 2) continue; // v4-regels hebben 4 metrieken
            try {
                long q = Long.parseLong(f[0].trim());
                double[][] cell = new double[METRICS][2];
                int metricsInLine = Math.min(METRICS, (f.length - 1) / 2);
                for (int m = 0; m < metricsInLine; m++) {
                    String sum = f[1 + m * 2].trim(), cnt = f[2 + m * 2].trim();
                    if (!sum.isEmpty() && !cnt.isEmpty()) {
                        cell[m][0] = Double.parseDouble(sum);
                        cell[m][1] = Integer.parseInt(cnt);
                    }
                }
                a.data.put(q, cell);
            } catch (Exception ignored) { /* kapotte regel overslaan */ }
        }
        return a;
    }
}
