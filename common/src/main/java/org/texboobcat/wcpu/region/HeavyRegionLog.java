package org.texboobcat.wcpu.region;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Appends a line to {@code logs/wcpu-heavy-regions.txt} when one region keeps using a large part
 * of the tick budget for a long time, so a slow server can be traced to the area that causes it.
 * One line per region at most every ten minutes.
 */
public final class HeavyRegionLog {

    static final long THRESHOLD_NANOS = 20_000_000L;
    static final long SUSTAINED_NANOS = 30_000_000_000L;
    static final long REPEAT_NANOS = 600_000_000_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger(HeavyRegionLog.class);

    private HeavyRegionLog() { }

    /** Per-region state: a smoothed tick time and when it first went over the threshold. */
    static final class Tracker {
        private double average;
        private long heavySince;
        private long lastReport;

        /** Feeds one tick and returns true when a line should be written now. */
        synchronized boolean observe(long nowNanos, long tickNanos) {
            this.average = this.average * 0.95 + tickNanos * 0.05;
            if (this.average < THRESHOLD_NANOS) {
                this.heavySince = 0L;
                return false;
            }
            if (this.heavySince == 0L) {
                this.heavySince = nowNanos;
            }
            boolean sustained = nowNanos - this.heavySince >= SUSTAINED_NANOS;
            boolean due = this.lastReport == 0L || nowNanos - this.lastReport >= REPEAT_NANOS;
            if (sustained && due) {
                this.lastReport = nowNanos;
                return true;
            }
            return false;
        }

        synchronized double averageMillis() {
            return this.average / 1_000_000.0;
        }
    }

    private static String millis(double nanos) {
        return String.format(java.util.Locale.ROOT, "%.1f", nanos / 1_000_000.0);
    }

    static void report(Region region, double averageMillis) {
        String level = "?";
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            if (index.regionizer().regions().contains(region)) {
                level = index.levelKey();
                break;
            }
        }
        String line = LocalDateTime.now().withNano(0) + " level=" + level + " region=#" + region.id()
            + " avgTickMs=" + String.format(java.util.Locale.ROOT, "%.1f", averageMillis)
            + " chunks=" + region.chunkSpan() + " tickDivisor=" + region.tickDivisor()
            + " thread=" + region.lastThreadName()
            + " entities=" + region.load().entityCount()
            + " blockEntities=" + region.load().blockEntityCount()
            + " entityMs=" + millis(region.load().average(RegionLoad.Metric.ENTITY))
            + " blockEntityMs=" + millis(region.load().average(RegionLoad.Metric.BLOCK_ENTITY))
            + " scheduledMs=" + millis(region.load().average(RegionLoad.Metric.SCHEDULED))
            + " (over " + THRESHOLD_NANOS / 1_000_000L + " ms for " + SUSTAINED_NANOS / 1_000_000_000L
            + " s)\n";
        try {
            Path dir = Path.of("logs");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("wcpu-heavy-regions.txt"), line, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("wcpu: could not write the heavy-region log", failure);
        }
    }
}
