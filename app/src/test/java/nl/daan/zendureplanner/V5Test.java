package nl.daan.zendureplanner;

import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** v5: HomeWizard zonne-meter als bron voor werkelijke zon. */
public class V5Test {

    private long ms(String local) throws Exception {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT);
        f.setTimeZone(DayUtil.TZ);
        return f.parse(local).getTime();
    }

    @Test public void solarMeterParser() throws Exception {
        // Fixture naar HomeWizard /api/v1/data (kWh-meter, docs
        // api-documentation.homewizard.com): active_power_w = opbrengst
        String json = "{\"wifi_ssid\":\"Thuis\",\"wifi_strength\":80,"
                + "\"total_power_import_kwh\":1234.567,"
                + "\"total_power_export_kwh\":12.3,\"active_power_w\":842.0,"
                + "\"active_power_l1_w\":842.0,\"active_voltage_v\":231.0}";
        P1 m = P1.parse(json);
        assertEquals(842.0, m.activePowerW, 0.001);
        assertEquals("http://192.168.86.50/api/v1/data", P1.url("192.168.86.50"));
    }

    @Test public void solarMeterAggregationAndLoad() throws Exception {
        Actuals a = new Actuals();
        long t = ms("2026-12-28 12:05");
        long day = DayUtil.dayStartEpochMin(t, 0);
        // Twee metingen in hetzelfde kwartier: gemiddelde 800 W zon
        a.recordSolarMeter(t, 700);
        a.recordSolarMeter(t + 60000, 900);
        a.recordZendure(t, 60, 200, 0);   // accu laadt 200 W, geen DC-zon
        a.recordGrid(t, -100);            // 100 W teruglevering
        assertTrue(a.solarMeterMeasuredOnDay(day));
        assertTrue(a.solarMeasuredOnDay(day));
        assertEquals(800.0, a.bestSolarSeriesForDay(day)[48], 0.01);
        // verbruik = net + zon - acculading = -100 + 800 - 200 = 500
        assertEquals(500.0, a.loadSeriesForDay(day)[48], 0.01);
    }

    @Test public void solarMeterPriorityOverZendureAndClamp() throws Exception {
        Actuals a = new Actuals();
        long t = ms("2026-12-28 12:05");
        long day = DayUtil.dayStartEpochMin(t, 0);
        a.recordZendure(t, 60, 0, 900);   // Zendure zegt 900 W
        a.recordSolarMeter(t, 300);       // zonne-meter wint
        assertEquals(300.0, a.bestSolarSeriesForDay(day)[48], 0.01);
        // Nachtelijke ruis negatief -> geklemd op 0, wel "gemeten"
        Actuals b = new Actuals();
        long night = ms("2026-12-28 23:05");
        b.recordSolarMeter(night, -4);
        long bday = DayUtil.dayStartEpochMin(night, 0);
        assertTrue(b.solarMeterMeasuredOnDay(bday));
        assertEquals(0.0, b.bestSolarSeriesForDay(bday)[92], 0.01);
    }

    @Test public void oldActualsFormatStillParses() throws Exception {
        // v4-regel met 4 metrieken mag niet verloren gaan bij update
        long t = ms("2026-12-27 12:05");
        long q = DayUtil.quarterStartEpochMin(t);
        String old = q + ";60.00;1;200.00;1;0.00;1;-300.00;1\n";
        Actuals a = Actuals.parse(old);
        assertEquals(60.0, a.valueAt(q, Actuals.SOC), 0.01);
        assertEquals(-300.0, a.valueAt(q, Actuals.GRID), 0.01);
        // Round-trip met zonne-meter
        a.recordSolarMeter(t, 500);
        Actuals b = Actuals.parse(a.serialize());
        assertEquals(500.0, b.valueAt(q, Actuals.SOLAR_METER), 0.01);
        assertEquals(60.0, b.valueAt(q, Actuals.SOC), 0.01);
    }
}
