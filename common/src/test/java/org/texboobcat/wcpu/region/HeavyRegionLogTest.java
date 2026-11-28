package org.texboobcat.wcpu.region;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HeavyRegionLogTest {
    private static final long TICK = 50_000_000L;

    @Test
    void quietRegionNeverReports() {
        HeavyRegionLog.Tracker tracker = new HeavyRegionLog.Tracker();
        for (int i = 0; i < 10_000; i++) {
            assertFalse(tracker.observe(i * TICK, 5_000_000L));
        }
    }

    @Test
    void sustainedHeavyRegionReportsOnceThenWaits() {
        HeavyRegionLog.Tracker tracker = new HeavyRegionLog.Tracker();
        int reports = 0;
        long now = TICK;
        for (int i = 0; i < 1000; i++) {   // 50 s of 30 ms ticks
            reports += tracker.observe(now, 30_000_000L) ? 1 : 0;
            now += TICK;
        }
        assertTrue(reports == 1, "expected one report, got " + reports);
    }

    @Test
    void shortSpikeDoesNotReport() {
        HeavyRegionLog.Tracker tracker = new HeavyRegionLog.Tracker();
        long now = TICK;
        for (int i = 0; i < 100; i++) {   // 5 s heavy
            assertFalse(tracker.observe(now, 60_000_000L));
            now += TICK;
        }
        for (int i = 0; i < 400; i++) {
            assertFalse(tracker.observe(now, 2_000_000L));
            now += TICK;
        }
    }
}
