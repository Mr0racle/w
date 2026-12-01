package org.texboobcat.wcpu.region;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import org.slf4j.Logger;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Publishes complete worker-facing topology snapshots.
 *
 * <p>Capture and publication are deliberately kept outside LevelRegionIndex so the level tick
 * coordinator does not accumulate more topology bookkeeping complexity. Call {@link #publish}
 * only after the caller has completed the appropriate topology barrier and listener callbacks.</p>
 */
public final class RegionOwnershipPublisher {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final AtomicReference<RegionOwnershipSnapshot> current =
        new AtomicReference<>(RegionOwnershipSnapshot.empty());

    private volatile long lastBuildNanos;
    private volatile long peakBuildNanos;
    private volatile long successfulPublications;
    private volatile long failedPublications;
    private volatile int lastSectionCount;

    public RegionOwnershipSnapshot snapshot() {
        return this.current.get();
    }

    /**
     * Shared reference for worker contexts. A task spanning ticks resolves the latest published
     * topology on each ownership check rather than retaining a stale snapshot.
     */
    public AtomicReference<RegionOwnershipSnapshot> reference() {
        return this.current;
    }

    /** Duration of the most recent snapshot capture attempt, whether it succeeded or failed. */
    public long lastBuildNanos() {
        return this.lastBuildNanos;
    }

    public long peakBuildNanos() {
        return this.peakBuildNanos;
    }

    public long successfulPublications() {
        return this.successfulPublications;
    }

    public long failedPublications() {
        return this.failedPublications;
    }

    /** Number of sections in the most recently published snapshot. */
    public int lastSectionCount() {
        return this.lastSectionCount;
    }

    private void recordBuildTime(long startedAt) {
        long elapsed = System.nanoTime() - startedAt;
        this.lastBuildNanos = elapsed;
        if (elapsed > this.peakBuildNanos) {
            this.peakBuildNanos = elapsed;
        }
    }

    /**
     * Builds before swapping. On an invariant failure, keeps the previous snapshot, disables
     * parallel ticking for the session, and waits for already-dispatched tasks to drain.
     */
    public void publish(long version, Regionizer regionizer,
                        Int2ObjectMap<RegionTickState> states, String levelKey) {
        long startedAt = System.nanoTime();
        try {
            RegionOwnershipSnapshot next = RegionOwnershipSnapshot.capture(
                version, regionizer, states);
            this.current.set(next);
            this.recordBuildTime(startedAt);
            this.lastSectionCount = next.sectionCount();
            this.successfulPublications++;
        } catch (RuntimeException failure) {
            this.recordBuildTime(startedAt);
            this.failedPublications++;
            LOGGER.error("[{}] could not publish topology snapshot for version {}; "
                    + "keeping the previous snapshot and falling back to serial ticking",
                levelKey, version, failure);
            RegionTracker.degradeToSerial(
                "topology snapshot publication failed at version " + version, failure);
            if (RegionWorkers.anyTaskInFlight()) {
                RegionWorkers.awaitIdle();
            }
        }
    }
}
