package nl.daan.zendureplanner;

import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** v3: dag-splitsing, actuals-logging, Open-Meteo-parser. */
public class V3Test {

    private long ms(String local) throws Exception {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT);
        f.setTimeZone(DayUtil.TZ);
        return f.parse(local).getTime();
    }

    @Test public void daySplitTodayTomorrow() throws Exception {
        long now = ms("2026-12-27 20:50");
        long today = DayUtil.dayStartEpochMin(now, 0);
        long tomorrow = DayUtil.dayStartEpochMin(now, 1);
        assertEquals(96, DayUtil.quartersInDay(today));
        assertEquals(today + 96 * 15, tomorrow);
        assertEquals(83, DayUtil.indexInDay(today, DayUtil.quarterStartEpochMin(now)));
        assertEquals(-1, DayUtil.indexInDay(today, tomorrow));
        assertEquals(0, DayUtil.indexInDay(tomorrow, tomorrow));
        // DST-dagen 2026: 29 maart (23 uur) en 25 oktober (25 uur)
        assertEquals(92, DayUtil.quartersInDay(
                DayUtil.dayStartEpochMin(ms("2026-03-29 12:00"), 0)));
        assertEquals(100, DayUtil.quartersInDay(
                DayUtil.dayStartEpochMin(ms("2026-10-25 12:00"), 0)));
    }

    @Test public void priceDaySelection() throws Exception {
        long today = DayUtil.dayStartEpochMin(ms("2026-12-27 12:00"), 0);
        long tomorrow = DayUtil.dayStartEpochMin(ms("2026-12-27 12:00"), 1);
        Prices p = new Prices();
        for (int i = 0; i < 96; i++) p.eurPerKwh.put(today + i * 15L, 0.25);
        assertTrue(DayUtil.pricesComplete(p, today));
        assertFalse(DayUtil.pricesComplete(p, tomorrow));
        assertEquals(0, DayUtil.pricedQuarters(p, tomorrow));
        for (int i = 0; i < 96; i++) p.eurPerKwh.put(tomorrow + i * 15L, 0.30);
        assertTrue(DayUtil.pricesComplete(p, tomorrow));
    }

    @Test public void actualsAggregationAndGaps() throws Exception {
        Actuals a = new Actuals();
        long t1 = ms("2026-12-27 10:02"), t2 = ms("2026-12-27 10:10");
        a.recordZendure(t1, 60, 400, 500);
        a.recordZendure(t2, 62, 600, 700);
        a.recordGrid(t1, 100);
        long day = DayUtil.dayStartEpochMin(t1, 0);
        double[] soc = a.seriesForDay(day, Actuals.SOC);
        assertEquals(96, soc.length);
        assertEquals(61.0, soc[40], 0.01);           // gemiddelde 10:00-kwartier
        assertTrue(Double.isNaN(soc[39]));            // gat, geen interpolatie
        assertTrue(Double.isNaN(soc[41]));
        // Verbruik werkelijk = net + zon - acculading = 100 + 600 - 500
        double[] load = a.loadSeriesForDay(day);
        assertEquals(200.0, load[40], 0.01);
        assertTrue(Double.isNaN(load[41]));
        assertEquals(day + 40 * 15L, a.firstQuarterForDay(day));
        assertTrue(a.hasAnyForDay(day));
        assertFalse(a.hasAnyForDay(DayUtil.dayStartEpochMin(t1, 1)));
    }

    @Test public void actualsSerializeRoundTripAndPrune() throws Exception {
        Actuals a = new Actuals();
        a.recordZendure(ms("2026-12-20 09:05"), 50, -300, 0);
        a.recordZendure(ms("2026-12-27 09:05"), 55, 200, 100);
        Actuals b = Actuals.parse(a.serialize());
        long day = DayUtil.dayStartEpochMin(ms("2026-12-27 09:05"), 0);
        assertEquals(55.0, b.seriesForDay(day, Actuals.SOC)[36], 0.01);
        assertEquals(200.0, b.seriesForDay(day, Actuals.BATT)[36], 0.01);
        // Opruimen: ouder dan 7 dagen weg
        b.prune(ms("2026-12-28 12:00"));
        long oldDay = DayUtil.dayStartEpochMin(ms("2026-12-20 09:05"), 0);
        assertFalse(b.hasAnyForDay(oldDay));
        assertTrue(b.hasAnyForDay(day));
        // Kapotte regels crashen niet
        assertEquals(0, Actuals.parse("rommel\n1;2").size());
    }

    @Test public void openMeteoParse() throws Exception {
        // Fixture naar echte Open-Meteo-respons (27 dec 2026, Huis ter Heide)
        String json = "{\"latitude\":52.114,\"longitude\":5.278,"
                + "\"utc_offset_seconds\":3600,\"timezone\":\"Europe/Amsterdam\","
                + "\"hourly_units\":{\"time\":\"iso8601\","
                + "\"global_tilted_irradiance\":\"W/m²\"},"
                + "\"hourly\":{\"time\":[\"2026-12-27T11:00\",\"2026-12-27T12:00\","
                + "\"2026-12-27T13:00\",\"2026-12-28T12:00\"],"
                + "\"global_tilted_irradiance\":[292.0,417.7,420.1,227.8]}}";
        Forecast f = Forecast.parseOpenMeteo(json, 1.0);
        assertEquals("Open-Meteo, geijkt op historische opbrengst", f.source);
        // v7 geijkt: 420,1 W/m2 x coeff[dec][13]=1,250 = 525 W, punt op 12:30
        long t1230 = DayUtil.dayStartEpochMin(ms("2026-12-27 12:00"), 0) + 12 * 60 + 30;
        assertEquals(420.1 * Forecast.calibratedCoeff(12, 13), f.wattsAt(t1230), 1.0);
        // Dagenergie 27 dec = som uurvermogens (Wh)
        double expectWh = 292.0 * Forecast.calibratedCoeff(12, 11)
                + 417.7 * Forecast.calibratedCoeff(12, 12)
                + 420.1 * Forecast.calibratedCoeff(12, 13);
        assertEquals(expectWh, f.dayWh("2026-12-27"), 1.0);
        assertEquals(227.8 * Forecast.calibratedCoeff(12, 12), f.dayWh("2026-12-28"), 1.0);
        String url = Forecast.openMeteoUrl(52.12, 5.28, 35, 0);
        assertTrue(url.contains("global_tilted_irradiance"));
        assertTrue(url.contains("tilt=35"));
        assertTrue(url.contains("azimuth=0"));
    }
}
