package nl.daan.zendureplanner;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** v8: handmatige sturingstests — commando-JSON, caps, SOC-vrijgave,
 *  afwijkingsdetectie, vervalmeting, verouderde-data-beslissing, sn-parsing. */
public class V8Test {

    @Test public void commandJsonCharge() throws Exception {
        JSONObject root = new JSONObject(Control.commandJson("SN123", 100));
        assertEquals("SN123", root.getString("sn"));
        JSONObject p = root.getJSONObject("properties");
        assertEquals(1, p.getInt("smartMode"));
        assertEquals(1, p.getInt("acMode"));
        assertEquals(100, p.getInt("inputLimit"));
        assertEquals(0, p.getInt("outputLimit"));
    }

    @Test public void commandJsonDischargeAndIdle() throws Exception {
        JSONObject p = new JSONObject(Control.commandJson("SN123", -100))
                .getJSONObject("properties");
        assertEquals(2, p.getInt("acMode"));
        assertEquals(0, p.getInt("inputLimit"));
        assertEquals(100, p.getInt("outputLimit"));

        JSONObject idle = new JSONObject(Control.commandJson("SN123", 0))
                .getJSONObject("properties");
        assertEquals(2, idle.getInt("acMode"));
        assertEquals(0, idle.getInt("inputLimit"));
        assertEquals(0, idle.getInt("outputLimit"));
    }

    @Test public void commandCappedAt800() throws Exception {
        // v9: cap is 800 W (accumaximum), was 400 W in de v8-tests.
        assertEquals(800, Control.capWatts(2000));
        assertEquals(-800, Control.capWatts(-2000));
        assertEquals(100, Control.capWatts(100));
        JSONObject p = new JSONObject(Control.commandJson("SN123", 2000))
                .getJSONObject("properties");
        assertEquals(800, p.getInt("inputLimit"));
        assertEquals("http://192.168.1.60/properties/write",
                Control.writeUrl("192.168.1.60"));
    }

    @Test public void socGates() {
        assertTrue(Control.fullTestAllowed(91));
        assertFalse(Control.fullTestAllowed(90));
        assertFalse(Control.fullTestAllowed(9));
        assertFalse(Control.fullTestAllowed(Double.NaN));
        assertTrue(Control.emptyTestAllowed(9));
        assertFalse(Control.emptyTestAllowed(20));
        assertFalse(Control.emptyTestAllowed(50));
        assertFalse(Control.emptyTestAllowed(Double.NaN));
    }

    @Test public void staleDataDecision() {
        long now = 1000000L;
        assertFalse(Control.shouldStopForStaleData(now, now - 5000));
        assertFalse(Control.shouldStopForStaleData(now, now - 30000));
        assertTrue(Control.shouldStopForStaleData(now, now - 31000));
        assertTrue(Control.shouldStopForStaleData(now, 0));
    }

    @Test public void deviationNormalOperation() {
        Control.DeviationTracker t = new Control.DeviationTracker();
        assertFalse(t.addSample(100, 95));
        assertFalse(t.addSample(100, 110));
        assertFalse(t.addSample(-100, -90));
        assertFalse(t.addSample(0, 5));
        assertFalse(t.isStructural());
        assertEquals(0, t.deviatingSamples());
    }

    @Test public void deviationSecondControllerAtZero() {
        Control.DeviationTracker t = new Control.DeviationTracker();
        assertFalse(t.addSample(0, 300));   // 1x = nog geen structureel
        assertFalse(t.addSample(0, 320));
        assertTrue(t.addSample(0, 310));    // 3x achter elkaar = structureel
        assertTrue(t.lastReason().contains("0 W"));
    }

    @Test public void deviationOppositeDirectionAndNoResponse() {
        Control.DeviationTracker t = new Control.DeviationTracker();
        t.addSample(100, -200);
        t.addSample(100, -210);
        assertTrue(t.addSample(100, -190));
        assertTrue(t.lastReason().contains("tegengestelde"));

        // Commando komt niet aan: 100 W gevraagd, structureel 0 W gemeten.
        Control.DeviationTracker t2 = new Control.DeviationTracker();
        t2.addSample(100, 0);
        t2.addSample(100, 2);
        assertTrue(t2.addSample(100, 0));

        // Eén uitschieter tussen goede metingen telt niet als structureel.
        Control.DeviationTracker t3 = new Control.DeviationTracker();
        t3.addSample(100, 0);
        t3.addSample(100, 100);
        t3.addSample(100, 0);
        t3.addSample(100, 100);
        assertFalse(t3.isStructural());
    }

    @Test public void decayMeasurement() {
        Control.DecayTracker t = new Control.DecayTracker(0);
        assertFalse(t.addSample(5000, 10));     // nog niet aan het laden
        assertFalse(t.sawCharging());
        assertFalse(t.addSample(10000, 195));   // laadt
        assertTrue(t.sawCharging());
        assertFalse(t.addSample(60000, 190));
        assertFalse(t.addSample(120000, 5));    // eerste lage meting
        assertFalse(t.decayed());
        assertTrue(t.addSample(125000, 0));     // tweede lage = vervallen
        assertEquals(125, t.decaySeconds());
        assertEquals(195.0, t.peakW(), 0.1);
    }

    @Test public void decayNeverStartedIsNotDecayed() {
        Control.DecayTracker t = new Control.DecayTracker(0);
        t.addSample(5000, 0);
        t.addSample(10000, 3);
        t.addSample(15000, 0);
        assertFalse(t.decayed());
        assertEquals(-1, t.decaySeconds());
    }

    @Test public void snParsedFromReport() throws Exception {
        Zendure z = Zendure.parse("{\"sn\":\"ABC123\",\"product\":\"solarFlow2400AC\","
                + "\"properties\":{\"electricLevel\":9}}");
        assertEquals("ABC123", z.sn);
        assertEquals(9.0, z.socPercent, 0.1);
        Zendure noSn = Zendure.parse("{\"properties\":{\"electricLevel\":9}}");
        assertEquals(null, noSn.sn);
    }
}
