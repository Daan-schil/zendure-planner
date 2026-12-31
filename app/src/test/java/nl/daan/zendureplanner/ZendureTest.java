package nl.daan.zendureplanner;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ZendureTest {

    // Fixture naar het echte /properties/report-voorbeeld uit de
    // openHAB-community (SolarFlow 800 Pro), serienummer vervangen.
    private static final String REPORT =
            "{\"timestamp\":1786121190,\"messageId\":43,\"sn\":\"TESTSN\","
            + "\"version\":3,\"product\":\"solarFlow800Pro\",\"properties\":{"
            + "\"heatState\":0,\"packInputPower\":0,\"outputPackPower\":0,"
            + "\"outputHomePower\":221,\"remainOutTime\":23820,\"packState\":2,"
            + "\"electricLevel\":99,\"gridInputPower\":0,\"solarInputPower\":250,"
            + "\"acStatus\":1,\"acMode\":2,\"inputLimit\":0,\"outputLimit\":0,"
            + "\"socSet\":1000,\"minSoc\":100,\"inverseMaxPower\":800,"
            + "\"smartMode\":1,\"chargeMaxLimit\":800,\"packNum\":1,\"rssi\":-64},"
            + "\"packData\":[{\"sn\":\"PACKSN\",\"packType\":300,\"socLevel\":99,"
            + "\"state\":2,\"power\":4}]}";

    @Test public void reportParse() throws Exception {
        Zendure z = Zendure.parse(REPORT);
        assertEquals(99.0, z.socPercent, 0.1);
        assertTrue(z.hasSoc());
        assertEquals(221.0, z.outputHomeW, 0.1);
        assertEquals(250.0, z.solarInputW, 0.1);
        assertEquals(0.0, z.netPowerW(), 0.1);
        assertEquals(10.0, z.minSocPercent, 0.1);   // minSoc 100 = 10,0%
        assertEquals(100.0, z.maxSocPercent, 0.1);  // socSet 1000 = 100,0%
        assertEquals(2, z.acMode);
        assertEquals(1, z.smartMode);
        assertEquals("solarFlow800Pro", z.product);
        assertTrue(z.describe().contains("SOC 99%"));
    }

    @Test public void chargingSign() throws Exception {
        Zendure z = Zendure.parse("{\"properties\":{\"electricLevel\":62,"
                + "\"outputPackPower\":450,\"packInputPower\":0,"
                + "\"gridInputPower\":470,\"outputHomePower\":20}}");
        assertEquals(450.0, z.netPowerW(), 0.1);
        assertTrue(z.describe().contains("450 W laden"));
    }

    @Test public void dischargingSign() throws Exception {
        Zendure z = Zendure.parse("{\"properties\":{\"electricLevel\":62,"
                + "\"outputPackPower\":0,\"packInputPower\":380,"
                + "\"outputHomePower\":380}}");
        assertEquals(-380.0, z.netPowerW(), 0.1);
        assertTrue(z.describe().contains("380 W ontladen"));
    }

    @Test public void missingFieldsDoNotCrash() throws Exception {
        Zendure z = Zendure.parse("{\"properties\":{}}");
        assertTrue(Double.isNaN(z.socPercent));
        assertTrue(!z.hasSoc());
        assertTrue(Double.isNaN(z.netPowerW()));
        assertTrue(z.describe().contains("geen herkenbare velden"));
        Zendure flat = Zendure.parse("{\"electricLevel\":41}");
        assertEquals(41.0, flat.socPercent, 0.1);
    }

    @Test public void socFallbackFromPackData() throws Exception {
        Zendure z = Zendure.parse("{\"properties\":{},\"packData\":["
                + "{\"socLevel\":80},{\"socLevel\":60}]}");
        assertEquals(70.0, z.socPercent, 0.1);
        assertEquals(2, z.packCount);
    }

    @Test public void urlBuild() {
        assertEquals("http://192.168.1.60/properties/report",
                Zendure.url("192.168.1.60"));
        assertEquals("http://192.168.1.60/properties/report",
                Zendure.url("http://192.168.1.60/"));
    }
}
