package nl.daan.zendureplanner;

import java.util.Calendar;
import java.util.TimeZone;

/** Kalenderdag-helpers (Europe/Amsterdam), puur en unit-testbaar. */
public class DayUtil {
    public static final TimeZone TZ = TimeZone.getTimeZone("Europe/Amsterdam");

    /** Epoch-minuten van 00:00 lokale tijd op de dag van epochMs + dayOffset dagen. */
    public static long dayStartEpochMin(long epochMs, int dayOffset) {
        Calendar c = Calendar.getInstance(TZ);
        c.setTimeInMillis(epochMs);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_YEAR, dayOffset);
        return c.getTimeInMillis() / 60000L;
    }

    /** Aantal kwartieren in de kalenderdag die op dayStartEpochMin begint
     *  (96 normaal, 92/100 op DST-dagen). */
    public static int quartersInDay(long dayStartEpochMin) {
        long next = dayStartEpochMin(dayStartEpochMin * 60000L + 12L * 3600000L, 1);
        return (int) ((next - dayStartEpochMin) / 15L);
    }

    /** Start van het kwartier waarin epochMs valt, in epoch-minuten. */
    public static long quarterStartEpochMin(long epochMs) {
        Calendar c = Calendar.getInstance(TZ);
        c.setTimeInMillis(epochMs);
        c.set(Calendar.MINUTE, (c.get(Calendar.MINUTE) / 15) * 15);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis() / 60000L;
    }

    /** Index van epochMin binnen de dag (0 = 00:00), of -1 buiten de dag. */
    public static int indexInDay(long dayStartEpochMin, long epochMin) {
        long diff = epochMin - dayStartEpochMin;
        if (diff < 0) return -1;
        int idx = (int) (diff / 15L);
        return idx < quartersInDay(dayStartEpochMin) ? idx : -1;
    }

    /**
     * Nu-breuk (v4): verwachte/geplande reeks alleen vanaf het huidige
     * kwartier (index >= nowIndex), daarvoor NaN. Kopie, origineel blijft.
     */
    public static double[] expectedFromNow(double[] values, int nowIndex) {
        double[] out = new double[values.length];
        for (int i = 0; i < values.length; i++)
            out[i] = i >= nowIndex ? values[i] : Double.NaN;
        return out;
    }

    /**
     * Nu-breuk (v4): werkelijke reeks alleen t/m het huidige kwartier
     * (index <= nowIndex), daarna NaN. Kopie, origineel blijft.
     */
    public static double[] actualUntilNow(double[] values, int nowIndex) {
        double[] out = new double[values.length];
        for (int i = 0; i < values.length; i++)
            out[i] = i <= nowIndex ? values[i] : Double.NaN;
        return out;
    }

    /**
     * Gecombineerde planlijn (v6): laden positief, ontladen negatief.
     * Waar het plan bestaat maar niets gepland is, is de waarde 0 (lijn
     * loopt op de nullijn); waar geen plan is (alle invoer NaN, bijv.
     * buiten de horizon) blijft het NaN (gat).
     */
    public static double[] planCombined(double[] chargeGrid, double[] chargeSolar,
                                        double[] dischargeNeg) {
        int n = chargeGrid.length;
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            if (Double.isNaN(chargeGrid[i]) && Double.isNaN(chargeSolar[i])
                    && Double.isNaN(dischargeNeg[i])) {
                out[i] = Double.NaN;
            } else {
                out[i] = nz(chargeGrid[i]) + nz(chargeSolar[i]) + nz(dischargeNeg[i]);
            }
        }
        return out;
    }

    /**
     * Soort plan per kwartier voor de kleur van de gecombineerde lijn:
     * -1 = geen plan, 0 = niets gepland (nullijn, neutraal),
     * 1 = laden uit net, 2 = laden uit zon, 3 = ontladen.
     */
    public static int[] planKinds(double[] chargeGrid, double[] chargeSolar,
                                  double[] dischargeNeg) {
        int n = chargeGrid.length;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            if (Double.isNaN(chargeGrid[i]) && Double.isNaN(chargeSolar[i])
                    && Double.isNaN(dischargeNeg[i])) out[i] = -1;
            else if (nz(chargeGrid[i]) > 0) out[i] = 1;
            else if (nz(chargeSolar[i]) > 0) out[i] = 2;
            else if (nz(dischargeNeg[i]) < 0) out[i] = 3;
            else out[i] = 0;
        }
        return out;
    }

    private static double nz(double v) { return Double.isNaN(v) ? 0 : v; }

    /**
     * Rechteras-minimum zodat 0 op de rechteras exact samenvalt met 0 op
     * de linkeras (v6, SOC-staven vanaf de nullijn): de verhouding
     * onder/boven de nullijn is op beide assen gelijk. Bij links
     * -900..900 en rechts max 100 (%) geeft dit -100, dus 0% SOC ligt op
     * de 0 W-lijn en 100% bovenaan het positieve deel.
     */
    public static double alignedRightMin(double leftMin, double leftMax,
                                         double rightMax) {
        if (leftMax <= 0) return 0;
        return rightMax * leftMin / leftMax;
    }

    /** Hoeveel kwartieren van deze dag hebben een prijs? */
    public static int pricedQuarters(Prices prices, long dayStartEpochMin) {
        if (prices == null) return 0;
        int n = quartersInDay(dayStartEpochMin), count = 0;
        for (int i = 0; i < n; i++)
            if (prices.at(dayStartEpochMin + i * 15L) != null) count++;
        return count;
    }

    /** Prijzen voor deze dag (vrijwel) compleet bekend? */
    public static boolean pricesComplete(Prices prices, long dayStartEpochMin) {
        int n = quartersInDay(dayStartEpochMin);
        return pricedQuarters(prices, dayStartEpochMin) >= n - 2;
    }
}
