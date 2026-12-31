package nl.daan.zendureplanner;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class PlannerTest {
    private static final int N = 96;

    private Planner.Params params() {
        Planner.Params p = new Planner.Params();
        p.capacityKwh = 5.1; p.maxPowerW = 800; p.rte = 0.80;
        p.startSocKwh = 2.55; p.minSocKwh = 0.51; p.exportDiscountCt = 0;
        return p;
    }

    private double[] flat(double v) {
        double[] a = new double[N];
        java.util.Arrays.fill(a, v);
        return a;
    }

    /** (a) Veel zon: accu laadt uit zon, geen netladen. */
    @Test public void veelZonGeenNetladen() {
        double[] load = flat(300), solar = new double[N], price = flat(25);
        for (int i = 36; i < 68; i++) solar[i] = 2500; // 09:00-17:00
        for (int i = 72; i < 88; i++) price[i] = 45;   // avond duur
        Planner.Result r = Planner.plan(load, solar, price, params());
        System.out.println("[a] zonladen=" + r.solarChargeKwh + " netladen=" + r.gridChargeKwh
                + " ontladen=" + r.dischargeKwh + " besluit=" + r.decision);
        assertTrue("zonladen > 0", r.solarChargeKwh > 1.0);
        assertEquals("geen netladen", 0.0, r.gridChargeKwh, 0.001);
        assertTrue("ontladen in avond", r.dischargeKwh > 0.5);
    }

    /** (b) Weinig zon + spreiding >20 ct: netladen in goedkoopste kwartieren. */
    @Test public void weinigZonGroteSpreidingNetladen() {
        double[] load = flat(400), solar = flat(0), price = flat(30);
        for (int i = 8; i < 16; i++) price[i] = 12;    // 02:00-04:00 goedkoop
        for (int i = 72; i < 88; i++) price[i] = 48;   // avond duur, spreiding 36
        Planner.Result r = Planner.plan(load, solar, price, params());
        System.out.println("[b] netladen=" + r.gridChargeKwh + " gemCt=" + r.gridChargeAvgCt
                + " venster=" + r.gridFirst + "-" + r.gridLast
                + " ontladen=" + r.dischargeKwh + " besluit=" + r.decision);
        assertTrue("netladen > 0", r.gridChargeKwh > 0.1);
        assertTrue("alleen in goedkope kwartieren 8..15",
                r.gridFirst >= 8 && r.gridLast <= 15);
        assertTrue("gem. laadprijs ~12 ct", r.gridChargeAvgCt < 13);
        assertTrue("spreiding > 20", r.maxSpreadCt > 20);
    }

    /** (c) Weinig zon + spreiding <=20 ct: geen netladen, niets doen. */
    @Test public void weinigZonKleineSpreidingNietsDoen() {
        double[] load = flat(400), solar = flat(0), price = flat(30);
        for (int i = 8; i < 16; i++) price[i] = 22;
        for (int i = 72; i < 88; i++) price[i] = 36;   // spreiding 14
        Planner.Result r = Planner.plan(load, solar, price, params());
        System.out.println("[c] netladen=" + r.gridChargeKwh + " spreiding=" + r.maxSpreadCt
                + " besluit=" + r.decision);
        assertEquals(0.0, r.gridChargeKwh, 0.001);
        assertTrue(r.decision.contains("niets doen"));
    }

    /** (d) SOC binnen grenzen, vermogen <= 800 W, in alle scenario's. */
    @Test public void grenzen() {
        double[][][] scenarios = new double[3][][];
        double[] load = flat(300), solar = new double[N], price = flat(25);
        for (int i = 36; i < 68; i++) solar[i] = 3000;
        scenarios[0] = new double[][]{load, solar, price};
        double[] p2 = flat(30);
        for (int i = 8; i < 16; i++) p2[i] = 5;
        for (int i = 72; i < 88; i++) p2[i] = 60;
        scenarios[1] = new double[][]{flat(900), flat(0), p2};
        scenarios[2] = new double[][]{NormalProfile.quarters(), flat(100), p2};
        for (double[][] sc : scenarios) {
            Planner.Result r = Planner.plan(sc[0], sc[1], sc[2], params());
            for (int i = 0; i < N; i++) {
                assertTrue("SOC min", r.socEndKwh[i] >= 0.51 - 0.011);
                assertTrue("SOC max", r.socEndKwh[i] <= 5.1 + 0.011);
                assertTrue("zonladen <=800", r.chargeSolarW[i] <= 800.1);
                assertTrue("netladen <=800", r.chargeGridW[i] <= 800.1);
                assertTrue("ontladen <=800", r.dischargeW[i] <= 800.1);
                assertTrue("niet tegelijk laden+ontladen",
                        r.dischargeW[i] == 0 || (r.chargeGridW[i] == 0 && r.chargeSolarW[i] == 0));
            }
        }
        System.out.println("[d] grenzen ok in 3 scenario's");
    }

    /** Zonne-overschot gaat altijd eerst de accu in, ook bij hoge terugleverprijs. */
    @Test public void zonAltijdEerstAccuIn() {
        double[] load = flat(200), solar = new double[N], price = flat(50);
        for (int i = 40; i < 56; i++) { solar[i] = 1000; price[i] = 80; } // terugleveren lucratief
        Planner.Params p = params();
        p.startSocKwh = 0.51;
        Planner.Result r = Planner.plan(load, solar, price, p);
        System.out.println("[e] zonladen=" + r.solarChargeKwh + " export=" + r.totalExportKwh);
        assertTrue("overschot laadt accu ondanks hoge prijs", r.solarChargeKwh > 1.0);
    }
}
