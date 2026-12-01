package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.junit.jupiter.api.Test;
import org.texboobcat.wcpu.guard.RegionThreadContext;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionOwnershipSnapshotTest {

    @Test
    void publisherReportsCaptureCostAndSectionCount() {
        StateListener listener = new StateListener();
        Regionizer regionizer = new Regionizer(2, 2, listener);
        regionizer.queueAddChunk(0, 0);
        regionizer.update();

        RegionOwnershipPublisher publisher = new RegionOwnershipPublisher();
        publisher.publish(7L, regionizer, listener.states, "test");

        assertEquals(7L, publisher.snapshot().version());
        assertEquals(1, publisher.lastSectionCount());
        assertEquals(1L, publisher.successfulPublications());
        assertEquals(0L, publisher.failedPublications());
        assertTrue(publisher.lastBuildNanos() >= 0L);
        assertTrue(publisher.peakBuildNanos() >= publisher.lastBuildNanos());
    }

    @Test
    void previousSnapshotRemainsStableAfterRegionsMerge() {
        StateListener listener = new StateListener();
        Regionizer regionizer = new Regionizer(2, 2, listener);
        regionizer.queueAddChunk(0, 0);   // section 0
        regionizer.queueAddChunk(32, 0);  // section 8, outside merge radius
        regionizer.update();

        long leftSection = RegionSectionPos.fromChunk(0, 0, 2);
        long rightSection = RegionSectionPos.fromChunk(32, 0, 2);
        RegionOwnershipSnapshot before = RegionOwnershipSnapshot.capture(
            4L, regionizer, listener.states);
        RegionOwnershipSnapshot.Owner oldLeft = before.ownerForSection(leftSection);
        RegionOwnershipSnapshot.Owner oldRight = before.ownerForSection(rightSection);

        assertNotNull(oldLeft);
        assertNotNull(oldRight);
        assertNotEquals(oldLeft.regionId(), oldRight.regionId());

        // Sections 2, 4 and 6 form a bridge between the two original regions.
        regionizer.queueAddChunk(8, 0);
        regionizer.queueAddChunk(16, 0);
        regionizer.queueAddChunk(24, 0);
        regionizer.update();

        RegionOwnershipSnapshot after = RegionOwnershipSnapshot.capture(
            5L, regionizer, listener.states);
        RegionOwnershipSnapshot.Owner newLeft = after.ownerForSection(leftSection);
        RegionOwnershipSnapshot.Owner newRight = after.ownerForSection(rightSection);

        assertEquals(1, regionizer.regionCount());
        assertNotNull(newLeft);
        assertNotNull(newRight);
        assertEquals(newLeft.regionId(), newRight.regionId());

        // The previously published mapping still describes its original topology.
        assertEquals(oldLeft.regionId(), before.ownerForSection(leftSection).regionId());
        assertEquals(oldRight.regionId(), before.ownerForSection(rightSection).regionId());
        assertEquals(4L, before.version());
        assertEquals(5L, after.version());
    }

    @Test
    void oldWorkerBindingResolvesTheLatestSnapshotAfterSplit() {
        StateListener listener = new StateListener();
        Regionizer regionizer = new Regionizer(2, 2, listener);
        regionizer.queueAddChunk(0, 0);  // section 0
        regionizer.queueAddChunk(8, 0);  // section 2; joined by merge radius
        regionizer.update();

        long rightChunk = chunkKey(8, 0);
        Region original = regionizer.regionForChunk(0, 0);
        RegionOwnershipSnapshot before = RegionOwnershipSnapshot.capture(
            10L, regionizer, listener.states);
        AtomicReference<RegionOwnershipSnapshot> published = new AtomicReference<>(before);

        assertTrue(before.ownsChunk(original.id(), rightChunk));
        assertFalse(before.isSibling(original.id(), rightChunk));

        // This is the same context shape used by a worker task that can outlive a server tick.
        RegionThreadContext.enter(original, "minecraft:overworld", published);
        try {
            assertTrue(RegionThreadContext.currentBinding().snapshot()
                .ownsChunk(original.id(), rightChunk));

            CutLine cut = new CutLine(CutLine.Axis.X, 1, 0, 0);
            assertEquals(1, regionizer.applyCut(cut));
            RegionOwnershipSnapshot after = RegionOwnershipSnapshot.capture(
                11L, regionizer, listener.states);

            published.set(after);

            // Without a fresh lookup, this task would still believe it owned both halves.
            assertFalse(RegionThreadContext.currentBinding().snapshot()
                .ownsChunk(original.id(), rightChunk));
            assertTrue(RegionThreadContext.currentBinding().snapshot()
                .isSibling(original.id(), rightChunk));
            assertTrue(RegionThreadContext.currentBinding().snapshot()
                .isSiblingSection(original.id(), RegionSectionPos.fromChunk(8, 0, 2)));

            // Existing snapshot holders remain immutable.
            assertTrue(before.ownsChunk(original.id(), rightChunk));
            assertFalse(before.isSibling(original.id(), rightChunk));
        } finally {
            RegionThreadContext.exit();
        }
    }

    @Test
    void snapshotReferencesLiveAtomicRegionActivityState() {
        StateListener listener = new StateListener();
        Regionizer regionizer = new Regionizer(2, 2, listener);
        regionizer.queueAddChunk(0, 0);
        regionizer.update();

        Region region = regionizer.regionForChunk(0, 0);
        RegionOwnershipSnapshot snapshot = RegionOwnershipSnapshot.capture(
            1L, regionizer, listener.states);
        RegionOwnershipSnapshot.Owner owner = snapshot.ownerForChunk(chunkKey(0, 0));

        assertNotNull(owner);
        assertEquals(region.id(), owner.regionId());
        assertFalse(owner.state().isInFlight());
        assertTrue(owner.state().tryClaim());
        try {
            assertTrue(snapshot.ownerForSection(
                RegionSectionPos.fromChunk(0, 0, 2)).state().isInFlight());
        } finally {
            owner.state().release();
        }
        assertFalse(owner.state().isInFlight());
    }

    @Test
    void absentSectionsHaveNoOwner() {
        Regionizer regionizer = new Regionizer(2, 2, RegionizerListener.NOOP);
        RegionOwnershipSnapshot snapshot = RegionOwnershipSnapshot.capture(
            0L, regionizer, new Int2ObjectOpenHashMap<>());

        assertNull(snapshot.ownerForSection(RegionSectionPos.pack(100, -100)));
        assertEquals(0, snapshot.sectionCount());
    }

    private static long chunkKey(int x, int z) {
        return ((long) z << 32) | (x & 0xFFFFFFFFL);
    }

    private static final class StateListener implements RegionizerListener {
        private final Int2ObjectOpenHashMap<RegionTickState> states =
            new Int2ObjectOpenHashMap<>();

        @Override
        public void onRegionCreated(Region region) {
            this.states.putIfAbsent(region.id(), new RegionTickState(region.id()));
        }

        @Override
        public void onRegionsMerged(Region survivor, java.util.List<Region> merged) {
            RegionTickState target = this.states.get(survivor.id());
            for (Region absorbed : merged) {
                RegionTickState source = this.states.get(absorbed.id());
                if (source != null) {
                    target.absorb(source);
                }
            }
        }

        @Override
        public void onRegionDestroyed(Region region) {
            this.states.remove(region.id());
        }
    }
}
