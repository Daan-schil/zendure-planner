package nl.daan.zendureplanner;
import org.junit.Test;
import static org.junit.Assert.*;
public class V7Test {
    @Test public void calibratedCoeffsSane() {
        // Geijkt op dec 2025-nov 2026: globale factor ~1,74 i.p.v. 3,6x0,85=3,06
        assertEquals(1.740, Forecast.CALIBRATED_GLOBAL, 0.01);
        for (int m = 1; m <= 12; m++)
            for (int h = 0; h < 24; h++) {
                double c = Forecast.calibratedCoeff(m, h);
                assertTrue(c >= 0 && c <= 4.0);
            }
        // Zomer-middag levert meer per W/m2 dan winter-ochtend (schaduw/orientatie)
        assertTrue(Forecast.calibratedCoeff(6, 13) > Forecast.calibratedCoeff(12, 10));
        // Ongeldige invoer -> globale factor
        assertEquals(Forecast.CALIBRATED_GLOBAL, Forecast.calibratedCoeff(13, 5), 0.001);
    }
    @Test public void correctionFactorScales() throws Exception {
        String json = "{\"hourly\":{\"time\":[\"2026-06-15T13:00\"],"
                + "\"global_tilted_irradiance\":[800.0]}}";
        Forecast f1 = Forecast.parseOpenMeteo(json, 1.0);
        Forecast f2 = Forecast.parseOpenMeteo(json, 0.5);
        long t = f1.watts.firstKey();
        assertEquals(800.0 * Forecast.calibratedCoeff(6, 13), f1.wattsAt(t), 1.0);
        assertEquals(f1.wattsAt(t) / 2, f2.wattsAt(t), 1.0);
    }
}
