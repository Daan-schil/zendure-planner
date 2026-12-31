package nl.daan.zendureplanner;

import org.junit.Test;


import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ParserTest {

    @Test public void forecastSolarParse() throws Exception {
        String json = "{\"result\":{\"watts\":{\"2026-12-27T08:00:00+00:00\":0,"
                + "\"2026-12-27T09:00:00+00:00\":600,\"2026-12-27T10:00:00+00:00\":1200},"
                + "\"watt_hours_day\":{\"2026-12-27\":4200}},"
                + "\"message\":{\"code\":0,\"type\":\"success\"}}";
        Forecast f = Forecast.parse(json);
        assertEquals(4200.0, f.dayWh("2026-12-27"), 0.1);
        long t9 = Prices.parseIso("2026-12-27T09:00:00Z");
        assertEquals(600.0, f.wattsAt(t9), 0.1);
        assertEquals(900.0, f.wattsAt(t9 + 30), 0.1); // interpolation
    }

    @Test public void zonneplanParse() throws Exception {
        String json = "{\"chart\":{\"series\":{\"prices\":["
                + "{\"start_date\":\"2026-12-27T07:00:00+00:00\","
                + "\"price_tax_included\":{\"amount\":4508988}},"
                + "{\"start_date\":\"2026-12-27T07:15:00+00:00\","
                + "\"price_tax_included\":{\"amount\":1000000}}]}}}";
        Prices p = Prices.parseZonneplan(json);
        long t = Prices.parseIso("2026-12-27T08:00:00+01:00"); // = 07:00Z
        assertEquals(0.4508988, p.at(t), 0.0000001);
        assertEquals(0.10, p.at(t + 15), 0.0000001);
    }

    @Test public void energyZeroParse() throws Exception {
        String json = "{\"base\":[{\"start\":\"2026-12-26T23:00:00Z\","
                + "\"price\":{\"value\":\"0.01741\"}}],"
                + "\"all_in_with_vat\":[{\"start\":\"2026-12-26T23:00:00Z\","
                + "\"price\":{\"value\":\"0.25123\"}}]}";
        Prices p = Prices.parseEnergyZero(json);
        long t = Prices.parseIso("2026-12-27T00:00:00+01:00");
        assertEquals(0.25123, p.at(t), 0.00001);
        assertTrue(p.source.contains("indicatief"));
    }

    @Test public void p1Parse() throws Exception {
        P1 p = P1.parse("{\"active_power_w\":-812,\"total_power_import_t1_kwh\":1000.5,"
                + "\"total_power_import_t2_kwh\":2000.5,\"total_power_export_t1_kwh\":500.5,"
                + "\"total_power_export_t2_kwh\":600.5}");
        assertEquals(-812.0, p.activePowerW, 0.1);
        assertTrue(p.hasTotals);
        assertEquals("http://192.168.1.50/api/v1/data", P1.url("192.168.1.50"));
    }

    @Test public void normalProfile() {
        assertEquals(96, NormalProfile.quarters().length);
        assertEquals(10.9, NormalProfile.dayKwh(), 0.001);
        double max = 0; int argmax = -1;
        double[] q = NormalProfile.quarters();
        for (int i = 0; i < 96; i++) if (q[i] > max) { max = q[i]; argmax = i; }
        assertTrue("avondpiek rond 18:30, was kwartier " + argmax, argmax >= 72 && argmax <= 76);
        assertTrue("piek ca. 2,45 kW, was " + max, max > 1800 && max < 3000);
    }
}
