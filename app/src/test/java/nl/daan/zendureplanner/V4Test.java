package nl.daan.zendureplanner;

import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** v4: nu-breuk in grafiekdata, Open-Meteo multi-model mediaan. */
public class V4Test {

    private long ms(String local) throws Exception {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT);
        f.setTimeZone(DayUtil.TZ);
        return f.parse(local).getTime();
    }

    @Test public void nowSplitExpectedAndActual() {
        double[] v = {10, 20, 30, 40, 50};
        double[] exp = DayUtil.expectedFromNow(v, 2);
        assertTrue(Double.isNaN(exp[0]) && Double.isNaN(exp[1]));
        assertEquals(30, exp[2], 0.001);   // huidig kwartier telt mee
        assertEquals(50, exp[4], 0.001);
        double[] act = DayUtil.actualUntilNow(v, 2);
        assertEquals(10, act[0], 0.001);
        assertEquals(30, act[2], 0.001);   // lijnen raken elkaar bij "nu"
        assertTrue(Double.isNaN(act[3]) && Double.isNaN(act[4]));
        // Origineel ongemoeid
        assertEquals(10, v[0], 0.001);
        // Randen: nu aan het begin / einde van de dag
        assertEquals(10, DayUtil.expectedFromNow(v, 0)[0], 0.001);
        assertTrue(Double.isNaN(DayUtil.actualUntilNow(v, 0)[1]));
        assertEquals(50, DayUtil.actualUntilNow(v, 4)[4], 0.001);
        assertTrue(Double.isNaN(DayUtil.expectedFromNow(v, 4)[3]));
    }

    @Test public void solarActualOnlyWhenMeasured() throws Exception {
        // AC-koppeling: solarInputPower altijd 0 -> niet gemeten, netto-lijn
        Actuals a = new Actuals();
        long t = ms("2026-12-27 12:05");
        a.recordZendure(t, 60, 200, 0);      // accu laadt 200 W, zon 0
        a.recordGrid(t, -300);               // 300 W teruglevering
        long day = DayUtil.dayStartEpochMin(t, 0);
        assertTrue(!a.solarMeasuredOnDay(day));
        // verbruik - zon = net - acculading = -300 - 200 = -500 (overschot)
        assertEquals(-500.0, a.netLoadSeriesForDay(day)[48], 0.01);
        // Panelen DC op Zendure: solarInputPower > 0 -> wel gemeten
        Actuals b = new Actuals();
        b.recordZendure(t, 60, 200, 900);
        b.recordGrid(t, -300);
        assertTrue(b.solarMeasuredOnDay(day));
        // verbruik = net + zon - acculading = -300 + 900 - 200 = 400
        assertEquals(400.0, b.loadSeriesForDay(day)[48], 0.01);
    }

    @Test public void medianOddEven() {
        assertEquals(420.1, Forecast.median(
                Arrays.asList(420.1, 303.3, 493.3)), 0.001);
        assertEquals(150.0, Forecast.median(
                Arrays.asList(100.0, 200.0)), 0.001);
        assertEquals(42.0, Forecast.median(Arrays.asList(42.0)), 0.001);
    }

    @Test public void openMeteoMultiModelMedian() throws Exception {
        // Fixture naar echte multi-model-respons 27 dec 2026 (geverifieerd):
        // sleutels global_tilted_irradiance_<model>
        String json = "{\"hourly\":{\"time\":[\"2026-12-27T12:00\",\"2026-12-27T13:00\"],"
                + "\"global_tilted_irradiance_knmi_seamless\":[417.7,420.1],"
                + "\"global_tilted_irradiance_icon_seamless\":[241.6,303.3],"
                + "\"global_tilted_irradiance_gfs_seamless\":[446.2,493.3]}}";
        Forecast f = Forecast.parseOpenMeteo(json, 1.0);
        assertEquals("Open-Meteo (mediaan 3 modellen), geijkt op historische opbrengst", f.source);
        // 13:00-uur: mediaan(420.1, 303.3, 493.3) = 420.1, punt op 12:30
        long t1230 = DayUtil.dayStartEpochMin(ms("2026-12-27 12:00"), 0) + 12 * 60 + 30;
        assertEquals(420.1 * Forecast.calibratedCoeff(12, 13), f.wattsAt(t1230), 1.0);
        // 12:00-uur: mediaan(417.7, 241.6, 446.2) = 417.7, punt op 11:30
        long t1130 = t1230 - 60;
        assertEquals(417.7 * Forecast.calibratedCoeff(12, 12), f.wattsAt(t1130), 1.0);
        String url = Forecast.openMeteoUrl(52.12, 5.28, 35, 0);
        assertTrue(url.contains("models=knmi_seamless,icon_seamless,gfs_seamless"));
    }

    @Test public void openMeteoModelMissingOrNull() throws Exception {
        // Eén model ontbreekt, ander heeft null: mediaan van de rest
        String json = "{\"hourly\":{\"time\":[\"2026-12-27T13:00\"],"
                + "\"global_tilted_irradiance_knmi_seamless\":[420.1],"
                + "\"global_tilted_irradiance_icon_seamless\":[null]}}";
        Forecast f = Forecast.parseOpenMeteo(json, 1.0);
        assertEquals("Open-Meteo (mediaan 2 modellen), geijkt op historische opbrengst", f.source);
        long t1230 = DayUtil.dayStartEpochMin(ms("2026-12-27 12:00"), 0) + 12 * 60 + 30;
        assertEquals(420.1 * Forecast.calibratedCoeff(12, 13), f.wattsAt(t1230), 1.0);
        // Twee modellen met waarden: gemiddelde van de twee middelste
        String json2 = "{\"hourly\":{\"time\":[\"2026-12-27T13:00\"],"
                + "\"global_tilted_irradiance_icon_seamless\":[300.0],"
                + "\"global_tilted_irradiance_gfs_seamless\":[500.0]}}";
        Forecast f2 = Forecast.parseOpenMeteo(json2, 1.0);
        assertEquals(400.0 * Forecast.calibratedCoeff(12, 13), f2.wattsAt(t1230), 1.0);
    }
}
