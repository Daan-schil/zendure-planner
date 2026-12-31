package nl.daan.zendureplanner;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** v6: instelbare prijs-spreiding, planlijn op nullijn, SOC-staven-schaal. */
public class V6Test {
    private static final int N = 96;

    private Planner.Params params(double minSpreadCt) {
        Planner.Params p = new Planner.Params();
        p.capacityKwh = 5.1; p.maxPowerW = 800; p.rte = 0.80;
        p.startSocKwh = 2.55; p.minSocKwh = 0.51; p.exportDiscountCt = 0;
        p.minSpreadCt = minSpreadCt;
        return p;
    }

    private double[] flat(double v) {
        double[] a = new double[N];
        java.util.Arrays.fill(a, v);
        return a;
    }

    /** Spreiding 15 ct: drempel 10 -> wel netladen, drempel 25 (en
     *  default 20) -> niet. Beslissingstekst toont de drempel. */
    @Test public void instelbareSpreidingDrempel() {
        double[] load = flat(400), solar = flat(0), price = flat(35);
        for (int i = 8; i < 16; i++) price[i] = 20;   // 02:00-04:00 goedkoop
        // duurste latere prijs 35 -> spreiding 15 ct
        Planner.Result laag = Planner.plan(load, solar, price, params(10));
        System.out.println("[v6] drempel 10: netladen=" + laag.gridChargeKwh
                + " besluit=" + laag.decision);
        assertEquals(15.0, laag.maxSpreadCt, 0.001);
        assertTrue("drempel 10, spreiding 15 -> netladen", laag.gridChargeKwh > 0.1);
        assertTrue("beslissing toont drempel 10", laag.decision.contains("> 10 ct"));

        Planner.Result hoog = Planner.plan(load, solar, price, params(25));
        System.out.println("[v6] drempel 25: netladen=" + hoog.gridChargeKwh
                + " besluit=" + hoog.decision);
        assertEquals("drempel 25, spreiding 15 -> geen netladen",
                0.0, hoog.gridChargeKwh, 0.001);
        assertTrue("beslissing toont drempel 25", hoog.decision.contains("<= 25 ct"));

        Planner.Result def = Planner.plan(load, solar, price, params(20));
        assertEquals("default 20, spreiding 15 -> geen netladen",
                0.0, def.gridChargeKwh, 0.001);
    }

    /** Drempel-validatie: klemmen op 0-100, ongeldig -> fallback. */
    @Test public void spreidingValidatie() {
        assertEquals(15.0, Planner.sanitizeMinSpreadCt(15, 20), 0.001);
        assertEquals(0.0, Planner.sanitizeMinSpreadCt(-5, 20), 0.001);
        assertEquals(100.0, Planner.sanitizeMinSpreadCt(150, 20), 0.001);
        assertEquals(20.0, Planner.sanitizeMinSpreadCt(Double.NaN, 20), 0.001);
        assertEquals(12.0, Planner.sanitizeMinSpreadCt(
                Double.POSITIVE_INFINITY, 12), 0.001);
    }

    /** Planlijn: 0 waar niets gepland is, NaN alleen buiten de horizon,
     *  soorten voor de kleur per kwartier. */
    @Test public void planlijnNullijnEnSoorten() {
        double nan = Double.NaN;
        double[] grid  = {0, nan, 500, 0, 0, 0};
        double[] solar = {0, nan, 0, 300, 0, 0};
        double[] dis   = {0, nan, 0, 0, -400, 0};
        double[] combined = DayUtil.planCombined(grid, solar, dis);
        int[] kinds = DayUtil.planKinds(grid, solar, dis);
        assertEquals("niets gepland -> 0 op nullijn", 0.0, combined[0], 0.001);
        assertTrue("geen plan -> gat", Double.isNaN(combined[1]));
        assertEquals(500.0, combined[2], 0.001);
        assertEquals(300.0, combined[3], 0.001);
        assertEquals(-400.0, combined[4], 0.001);
        assertEquals(0.0, combined[5], 0.001);
        assertEquals(0, kinds[0]);   // neutraal
        assertEquals(-1, kinds[1]);  // geen plan
        assertEquals(1, kinds[2]);   // net
        assertEquals(2, kinds[3]);   // zon
        assertEquals(3, kinds[4]);   // ontladen
        assertEquals(0, kinds[5]);
    }

    /** SOC-schaal: 0% op de 0 W-lijn, 100% bovenaan positief deel. */
    @Test public void socStavenUitgelijndeNullen() {
        // Links -900..900 W, rechts max 100% -> min -100
        assertEquals(-100.0, DayUtil.alignedRightMin(-900, 900, 100), 0.001);
        // Asymmetrisch: links -600..900 -> rechts min -66,7
        assertEquals(-200.0 / 3.0, DayUtil.alignedRightMin(-600, 900, 100), 0.001);
        // Positie van 0 is op beide assen dezelfde fractie van onderaf
        double fracL = (0.0 - (-900)) / (900 - (-900));
        double rMin = DayUtil.alignedRightMin(-900, 900, 100);
        double fracR0 = (0 - rMin) / (100 - rMin);
        assertEquals("0% SOC valt samen met 0 W", fracL, fracR0, 1e-9);
        double fracR100 = (100 - rMin) / (100 - rMin);
        assertEquals("100% bovenaan", 1.0, fracR100, 1e-9);
    }
}
