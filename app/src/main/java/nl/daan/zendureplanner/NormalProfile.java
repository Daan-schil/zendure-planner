package nl.daan.zendureplanner;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Vast 'normaal gebruik'-profiel, gedigitaliseerd uit Daans HomeWizard
 * Stroomtotaal-grafiek van maandag 21 december 2026 (netto 10,9 kWh, €3,98,
 * vrijwel geen teruglevering). Dit is een BENADERING op basis van de vorm
 * van de grafiek (nachtbasis 100-300 W, pieken ca. 1,5 kW rond 00:30,
 * 2,2 kW rond 02:45, 1,65 kW rond 09:15, 0,9 kW rond 10:15, 1,25 kW rond
 * 12:00, 2,45 kW rond 18:30, avondplateau 600-1000 W), genormaliseerd
 * zodat het dagtotaal exact 10,9 kWh is. Waarden zijn netto afname in W
 * per kwartier; er is (nog) geen weekdag/weekend-onderscheid en geen
 * historie-inschatting.
 */
public class NormalProfile {
    // Ankerpunten: {uur van de dag, Watt netto}
    private static final double[][] ANCHORS = {
            {0.00, 120}, {0.25, 150}, {0.50, 1100}, {0.75, 250},
            {1.00, 180}, {1.50, 220}, {2.00, 180}, {2.50, 250},
            {2.75, 1800}, {3.00, 300}, {3.50, 200}, {4.00, 220},
            {5.00, 180}, {6.00, 200}, {7.00, 220}, {8.00, 200},
            {9.00, 250}, {9.25, 1300}, {9.50, 300}, {10.00, 200},
            {10.25, 700}, {10.50, 250}, {11.00, 150}, {11.75, 150},
            {12.00, 1000}, {12.25, 300}, {13.00, 180}, {14.00, 150},
            {15.00, 200}, {16.00, 250}, {17.00, 350}, {17.50, 450},
            {18.00, 600}, {18.25, 1500}, {18.50, 2000}, {18.75, 1100},
            {19.00, 950}, {20.00, 800}, {21.00, 750}, {22.00, 700},
            {23.00, 550}, {23.50, 350}, {23.75, 220}, {24.00, 150},
    };

    private static final double[] QUARTERS = build();

    private static double[] build() {
        double[] q = new double[96];
        for (int i = 0; i < 96; i++) {
            double hour = i / 4.0 + 0.125; // midden van het kwartier
            q[i] = interpolate(hour);
        }
        double kwh = 0;
        for (double w : q) kwh += w * 0.25 / 1000.0;
        double scale = 10.9 / kwh; // normaliseer op dagtotaal 10,9 kWh
        for (int i = 0; i < 96; i++) q[i] *= scale;
        return q;
    }

    private static double interpolate(double hour) {
        for (int i = 1; i < ANCHORS.length; i++) {
            if (hour <= ANCHORS[i][0]) {
                double h0 = ANCHORS[i - 1][0], w0 = ANCHORS[i - 1][1];
                double h1 = ANCHORS[i][0], w1 = ANCHORS[i][1];
                return w0 + (w1 - w0) * (hour - h0) / (h1 - h0);
            }
        }
        return ANCHORS[ANCHORS.length - 1][1];
    }

    /** Verwachte netto afname (W) voor het kwartier dat begint op epochMin. */
    public static double expectedNetW(long epochMin) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("Europe/Amsterdam"));
        c.setTimeInMillis(epochMin * 60000L);
        int idx = c.get(Calendar.HOUR_OF_DAY) * 4 + c.get(Calendar.MINUTE) / 15;
        return QUARTERS[idx];
    }

    public static double[] quarters() { return QUARTERS.clone(); }

    public static double dayKwh() {
        double kwh = 0;
        for (double w : QUARTERS) kwh += w * 0.25 / 1000.0;
        return kwh;
    }
}
