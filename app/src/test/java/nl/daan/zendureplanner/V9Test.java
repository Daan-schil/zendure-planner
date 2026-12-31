package nl.daan.zendureplanner;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** v9: regellus-setpoint, dode band, modusovergangen, uitvalgatherkenning,
 *  tellers 7/30 dagen, socSet/minSoc-schaalconversie. */
public class V9Test {

    private Regulator.Input base() {
        Regulator.Input in = new Regulator.Input();
        in.socPercent = 50;
        in.minSocPercent = 10;
        in.maxSocPercent = 95;
        in.manualPowerW = 800;
        in.nowMs = 1000000L;
        in.lastDirectionChangeMs = 0;
        return in;
    }

    @Test public void manualChargeAndGoal() {
        Regulator.Input in = base();
        in.mode = Regulator.Mode.CHARGE_MAX;
        Regulator.Result r = Regulator.compute(in);
        assertEquals(800, r.setpointW);
        assertFalse(r.goalReached);

        in.socPercent = 95;
        in.previousSetpointW = 800;
        r = Regulator.compute(in);
        assertTrue(r.goalReached);
        assertEquals(0, r.setpointW);
    }

    @Test public void manualDischargeAndGoal() {
        Regulator.Input in = base();
        in.mode = Regulator.Mode.DISCHARGE_MIN;
        in.manualPowerW = 500;
        Regulator.Result r = Regulator.compute(in);
        assertEquals(-500, r.setpointW);
        assertFalse(r.goalReached);

        in.socPercent = 10;
        in.previousSetpointW = -500;
        r = Regulator.compute(in);
        assertTrue(r.goalReached);
        assertEquals(0, r.setpointW);
    }

    @Test public void manualPowerCappedAt800() {
        Regulator.Input in = base();
        in.mode = Regulator.Mode.CHARGE_MAX;
        in.manualPowerW = 2000;
        assertEquals(800, Regulator.compute(in).setpointW);
        assertEquals(800, Control.capWatts(2000));
        assertEquals(-800, Control.capWatts(-2000));
    }

    @Test public void autoGridChargeFollowsPlan() {
        Regulator.Input in = base();
        in.planChargeGridW = 640;
        in.p1NetW = 300;
        assertEquals(640, Regulator.compute(in).setpointW);
    }

    @Test public void autoSolarChargeLimitedToSurplus() {
        Regulator.Input in = base();
        in.planChargeSolarW = 800;
        // Huis levert 300 W terug terwijl accu stilstaat: overschot 300 W.
        in.p1NetW = -300;
        in.batteryNetW = 0;
        Regulator.Result r = Regulator.compute(in);
        assertEquals(300, r.setpointW);
        // Accu laadt al 300 W en net is 0: overschot is nog steeds 300 W.
        in.p1NetW = 0;
        in.batteryNetW = 300;
        in.previousSetpointW = 300;
        assertEquals(300, Regulator.compute(in).setpointW);
    }

    @Test public void autoDischargeLimitedToDeficit() {
        Regulator.Input in = base();
        in.planDischargeW = 800;
        in.p1NetW = 250;          // huis vraagt 250 W, accu stil
        in.batteryNetW = 0;
        assertEquals(-250, Regulator.compute(in).setpointW);
        // Geen tekort: niet terugleveren.
        in.p1NetW = -100;
        in.previousSetpointW = 0;
        assertEquals(0, Regulator.compute(in).setpointW);
    }

    @Test public void autoIdleStoresUnexpectedSurplus() {
        Regulator.Input in = base();
        in.p1NetW = -450;         // zonoverschot, plan zei niets
        Regulator.Result r = Regulator.compute(in);
        assertEquals(450, r.setpointW);
        assertTrue(r.reason.contains("zonne-overschot"));
        // Klein overschot binnen dode band: niets doen.
        in.p1NetW = -15;
        in.previousSetpointW = 0;
        assertEquals(0, Regulator.compute(in).setpointW);
    }

    @Test public void deadbandKeepsPreviousSetpoint() {
        Regulator.Input in = base();
        in.planChargeGridW = 610;
        in.previousSetpointW = 600;
        assertEquals(600, Regulator.compute(in).setpointW);
    }

    @Test public void slowRampLimitsStep() {
        Regulator.Input in = base();
        in.mode = Regulator.Mode.CHARGE_MAX;
        in.previousSetpointW = 100;
        // Bijregelen vanaf 100 W richting 800 W: stap max 200 W per cyclus.
        assertEquals(100 + Regulator.MAX_STEP_W, Regulator.compute(in).setpointW);
        // Starten vanuit stilstand mag direct naar het doel.
        in.previousSetpointW = 0;
        assertEquals(800, Regulator.compute(in).setpointW);
        in.previousSetpointW = 700;
        assertEquals(800, Regulator.compute(in).setpointW);
        // Naar 0 mag altijd in één keer.
        in.mode = Regulator.Mode.AUTO;
        in.previousSetpointW = 800;
        in.p1NetW = 100;
        assertEquals(0, Regulator.compute(in).setpointW);
    }

    @Test public void directionChangeWaits() {
        Regulator.Input in = base();
        in.planDischargeW = 500;
        in.p1NetW = 500;
        in.previousSetpointW = 400;                 // was aan het laden
        in.lastDirectionChangeMs = in.nowMs - 10000; // 10 s geleden
        Regulator.Result r = Regulator.compute(in);
        assertEquals(0, r.setpointW);
        assertTrue(r.reason.contains("richtingwissel"));
        // Na de minimumtijd mag het wel.
        in.lastDirectionChangeMs = in.nowMs - 61000;
        in.previousSetpointW = 0;
        assertEquals(-500, Regulator.compute(in).setpointW);
    }

    @Test public void socGuardsInAuto() {
        Regulator.Input in = base();
        in.socPercent = 96;
        in.planChargeGridW = 800;
        assertEquals(0, Regulator.compute(in).setpointW);
        in.socPercent = 9;
        in.planChargeGridW = 0;
        in.planDischargeW = 800;
        in.p1NetW = 800;
        assertEquals(0, Regulator.compute(in).setpointW);
    }

    @Test public void outageGapDetection() {
        long now = 10000000L;
        assertEquals(0, OutageLog.outageGapMs(now, 0));            // nooit gedraaid
        assertEquals(0, OutageLog.outageGapMs(now, now - 60000));  // hartslag vers
        assertEquals(0, OutageLog.outageGapMs(now, now - 120000)); // precies grens
        assertEquals(3600000L, OutageLog.outageGapMs(now, now - 3600000L));
    }

    @Test public void outageCountersWindows() {
        long now = 100 * OutageLog.DAY_MS;
        String text =
                (now - 1 * OutageLog.DAY_MS) + "|START|handmatig gestart\n"
                + (now - 2 * OutageLog.DAY_MS) + "|START|reboot van de telefoon\n"
                + (now - 2 * OutageLog.DAY_MS) + "|OUTAGE|1800000\n"
                + (now - 3 * OutageLog.DAY_MS) + "|CRASH|main: NullPointerException x\n"
                + (now - 10 * OutageLog.DAY_MS) + "|START|watchdog/herstart\n"
                + (now - 10 * OutageLog.DAY_MS) + "|OUTAGE|7200000\n"
                + (now - 40 * OutageLog.DAY_MS) + "|START|handmatig gestart\n"
                + "rommelregel zonder pipes\n";
        List<OutageLog.Event> events = OutageLog.parse(text);
        assertEquals(7, events.size());

        OutageLog.Counters c7 = OutageLog.counters(events, now, 7);
        assertEquals(2, c7.starts);
        assertEquals(1, c7.restarts);
        assertEquals(1, c7.crashes);
        assertEquals(1800000L, c7.outageMs);

        OutageLog.Counters c30 = OutageLog.counters(events, now, 30);
        assertEquals(3, c30.starts);
        assertEquals(2, c30.restarts);
        assertEquals(1, c30.crashes);
        assertEquals(9000000L, c30.outageMs);

        List<OutageLog.Event> last = OutageLog.last(events, 2);
        assertEquals(2, last.size());
        assertEquals("START", last.get(0).type); // nieuwste eerst
    }

    @Test public void outageEventRoundTrip() {
        OutageLog.Event e = new OutageLog.Event(123456L, "START",
                "handmatig gestart | met pipe\nen newline");
        List<OutageLog.Event> parsed = OutageLog.parse(OutageLog.format(e));
        assertEquals(1, parsed.size());
        assertEquals(123456L, parsed.get(0).tsMs);
        assertEquals("START", parsed.get(0).type);
        assertFalse(parsed.get(0).detail.contains("|"));
        assertEquals("30 min", OutageLog.fmtDuration(1800000L));
        assertEquals("2 u 0 min", OutageLog.fmtDuration(7200000L));
    }

    @Test public void socLimitsScaleConversion() throws Exception {
        assertEquals(100, Control.socTenths(10));
        assertEquals(950, Control.socTenths(95));
        assertEquals(1000, Control.socTenths(100));
        assertEquals(0, Control.socTenths(-5));
        assertEquals(1000, Control.socTenths(150));
        JSONObject root = new JSONObject(Control.limitsJson("SN123", 10, 95));
        assertEquals("SN123", root.getString("sn"));
        JSONObject p = root.getJSONObject("properties");
        assertEquals(0, p.getInt("smartMode"));   // persistent
        assertEquals(100, p.getInt("minSoc"));
        assertEquals(950, p.getInt("socSet"));
    }

    @Test public void modeParsing() {
        assertEquals(Regulator.Mode.AUTO, Regulator.modeFromString(null));
        assertEquals(Regulator.Mode.AUTO, Regulator.modeFromString("AUTO"));
        assertEquals(Regulator.Mode.CHARGE_MAX,
                Regulator.modeFromString("CHARGE_MAX"));
        assertEquals(Regulator.Mode.DISCHARGE_MIN,
                Regulator.modeFromString("DISCHARGE_MIN"));
    }
}
