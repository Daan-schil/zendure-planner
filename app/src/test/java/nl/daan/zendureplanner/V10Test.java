package nl.daan.zendureplanner;

import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** v10: regellog CSV-formattering/parsing, samenvatting, opschoning. */
public class V10Test {

    private Regellog.Row row(long ts, boolean active, double p1, double soc) {
        Regellog.Row r = new Regellog.Row();
        r.tsMs = ts;
        r.mode = "AUTO";
        r.active = active;
        r.p1NetW = p1;
        r.solarW = 500;
        r.solarSource = "meter";
        r.setpointW = 300;
        r.batteryW = 290;
        r.socPct = soc;
        return r;
    }

    @Test public void csvRoundTrip() {
        Regellog.Row r = row(1798714800000L, true, -150, 42);
        String line = Regellog.formatRow(r);
        Regellog.Row back = Regellog.parseRow(line);
        assertEquals(r.tsMs, back.tsMs);
        assertEquals("AUTO", back.mode);
        assertTrue(back.active);
        assertEquals(-150, back.p1NetW, 0.01);
        assertEquals(500, back.solarW, 0.01);
        assertEquals("meter", back.solarSource);
        assertEquals(300, back.setpointW);
        assertEquals(290, back.batteryW, 0.01);
        assertEquals(42, back.socPct, 0.01);
    }

    @Test public void csvEmptySolarAndHeader() {
        Regellog.Row r = row(1798714800000L, false, 100, 50);
        r.solarW = Double.NaN;
        r.solarSource = "none";
        Regellog.Row back = Regellog.parseRow(Regellog.formatRow(r));
        assertTrue(Double.isNaN(back.solarW));
        assertFalse(back.active);
        assertNull(Regellog.parseRow(Regellog.HEADER));
        assertNull(Regellog.parseRow("rommel"));
    }

    @Test public void summaryMath() {
        List<Regellog.Row> rows = new ArrayList<Regellog.Row>();
        long t0 = 1000000000000L;
        // 4 actieve cycli, 10 s uit elkaar: +360, -360, +30, 0 W
        rows.add(row(t0, true, 360, 40));
        rows.add(row(t0 + 10000, true, -360, 50));
        rows.add(row(t0 + 20000, true, 30, 60));
        rows.add(row(t0 + 30000, true, 0, 70));
        Regellog.Summary s = Regellog.summarize(rows, t0, t0 + 40000);
        assertEquals(4, s.cycles);
        assertEquals((360 + 360 + 30) / 4.0, s.avgAbsNetW, 0.01);
        // import: 360W*10s + 30W*10s = 1 + 0,0833 Wh; export: 360W*10s = 1 Wh
        assertEquals(1.0833, s.importWh, 0.001);
        assertEquals(1.0, s.exportWh, 0.001);
        assertEquals(50.0, s.pctWithin50, 0.01); // 30 en 0 binnen ±50
        assertEquals(55.0, s.avgSocPct, 0.01);
    }

    @Test public void summaryOnlyActiveAndWindow() {
        List<Regellog.Row> rows = new ArrayList<Regellog.Row>();
        long t0 = 1000000000000L;
        rows.add(row(t0, false, 1000, 50));          // watchdog-pauze
        rows.add(row(t0 + 10000, true, 100, 50));
        rows.add(row(t0 + 999999, true, 1000, 50));  // buiten venster
        Regellog.Summary s = Regellog.summarize(rows, t0, t0 + 60000);
        assertEquals(1, s.cycles);
        assertEquals(100, s.avgAbsNetW, 0.01);
    }

    @Test public void summaryGapCapped() {
        List<Regellog.Row> rows = new ArrayList<Regellog.Row>();
        long t0 = 1000000000000L;
        rows.add(row(t0, true, 360, 50));
        rows.add(row(t0 + 3600000, true, 0, 50)); // gat van een uur
        Regellog.Summary s = Regellog.summarize(rows, t0, t0 + 3700000);
        // eerste cyclus telt max 60 s: 360W * 60s = 6 Wh, niet 360 Wh
        assertEquals(6.0, s.importWh, 0.001);
    }

    @Test public void cleanupKeepsSevenDays() throws Exception {
        long now = System.currentTimeMillis();
        assertFalse(Regellog.isExpiredFile(Regellog.fileNameFor(now), now));
        assertFalse(Regellog.isExpiredFile(
                Regellog.fileNameFor(now - 6L * 24 * 3600000), now));
        assertTrue(Regellog.isExpiredFile(
                Regellog.fileNameFor(now - 7L * 24 * 3600000), now));
        assertFalse(Regellog.isExpiredFile("events.log", now));

        File dir = Files.createTempDirectory("regellog-test").toFile();
        File old = new File(dir, Regellog.fileNameFor(now - 10L * 24 * 3600000));
        File fresh = new File(dir, Regellog.fileNameFor(now));
        Files.write(old.toPath(), new byte[]{1});
        Files.write(fresh.toPath(), new byte[]{1});
        Regellog.cleanupOld(dir, now);
        assertFalse(old.exists());
        assertTrue(fresh.exists());
    }

    @Test public void writerAppendsWithHeaderOnce() throws Exception {
        File dir = Files.createTempDirectory("regellog-writer").toFile();
        long now = System.currentTimeMillis();
        Regellog.Writer w = new Regellog.Writer(dir);
        w.append(row(now, true, 100, 50));
        w.append(row(now + 10000, true, -100, 51));
        w.closeQuiet();
        List<String> lines = Files.readAllLines(
                new File(dir, Regellog.fileNameFor(now)).toPath());
        assertEquals(3, lines.size());
        assertEquals(Regellog.HEADER, lines.get(0));
        // Tweede schrijver (herstart) appendt zonder nieuwe header
        Regellog.Writer w2 = new Regellog.Writer(dir);
        w2.append(row(now + 20000, true, 0, 52));
        w2.closeQuiet();
        lines = Files.readAllLines(
                new File(dir, Regellog.fileNameFor(now)).toPath());
        assertEquals(4, lines.size());
        List<Regellog.Row> rows = Regellog.readRows(dir, now - 1000, now + 30000);
        assertEquals(3, rows.size());
    }
}
