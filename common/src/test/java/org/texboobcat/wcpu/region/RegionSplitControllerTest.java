package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionSplitControllerTest {

    // two bases of 3 sections joined by a street of 3 quiet sections
    private static final long[] LOAD = {40, 40, 40, 0, 0, 0, 40, 40, 40};

    private static final class FakeHost implements RegionSplitController.Host {
        final Regionizer regionizer = new Regionizer(2, 2, RegionizerListener.NOOP);
        long tick;
        int lanes = 2;
        long crossings;
        int barriers;

        FakeHost() {
            for (int x = 0; x < LOAD.length; x++) {
                regionizer.queueAddChunk(x * 4, 0);
            }
            regionizer.update();
            heavy(40_000_000L);
        }

        void heavy(long nanos) {
            // the cost is a moving average, so repeat until it has settled on nanos
            for (Region region : regionizer.regions()) {
                for (int i = 0; i < 80; i++) {
                    region.updateCost(nanos, 0L);
                }
            }
        }

        @Override
        public long serverTick() {
            return tick;
        }

        @Override
        public Regionizer regionizer() {
            return regionizer;
        }

        @Override
        public int lanes() {
            return lanes;
        }

        @Override
        public long crossings() {
            return crossings;
        }

        @Override
        public Long2LongMap sectionCosts(Region region) {
            Long2LongMap map = new Long2LongOpenHashMap();
            for (int x = 0; x < LOAD.length; x++) {
                map.put(RegionSectionPos.pack(x, 0), LOAD[x]);
            }
            return map;
        }

        @Override
        public void atBarrier(Runnable action) {
            barriers++;
            action.run();
        }

        // Runs the controller for this many ticks, keeping every region's cost as it is.
        void run(RegionSplitController controller, int ticks) {
            for (int i = 0; i < ticks; i++) {
                tick++;
                controller.tick();
            }
        }
    }

    private static RegionSplitController controller(FakeHost host) {
        return new RegionSplitController(host, new SplitPlanner());
    }

    @Test
    void doesNotCutBeforeTheRegionStaysOverloaded() {
        FakeHost host = new FakeHost();
        RegionSplitController controller = controller(host);

        host.run(controller, RegionSplitController.EVAL_INTERVAL * (RegionSplitController.OVERLOAD_EVALS - 1));

        assertTrue(controller.cuts().isEmpty());
        assertEquals(1, host.regionizer.regionCount());
    }

    @Test
    void cutsAfterSustainedOverload() {
        FakeHost host = new FakeHost();
        RegionSplitController controller = controller(host);

        host.run(controller, RegionSplitController.EVAL_INTERVAL * (RegionSplitController.OVERLOAD_EVALS + 1));

        assertEquals(1, controller.cuts().size());
        assertEquals(2, host.regionizer.regionCount());
        assertTrue(controller.lastDecision().startsWith("cut "), controller.lastDecision());
    }

    @Test
    void neverCutsWithASingleLane() {
        FakeHost host = new FakeHost();
        host.lanes = 1;
        RegionSplitController controller = controller(host);

        host.run(controller, 2000);

        assertTrue(controller.cuts().isEmpty());
    }

    @Test
    void neverCutsALightRegion() {
        FakeHost host = new FakeHost();
        host.heavy(1_000_000L);
        RegionSplitController controller = controller(host);

        host.run(controller, 2000);

        assertTrue(controller.cuts().isEmpty());
    }

    @Test
    void removesTheCutWhenTheSeamIsCrossedTooOften() {
        FakeHost host = new FakeHost();
        RegionSplitController controller = controller(host);
        host.run(controller, RegionSplitController.EVAL_INTERVAL * (RegionSplitController.OVERLOAD_EVALS + 1));
        assertEquals(1, controller.cuts().size());

        for (int eval = 0; eval < 3; eval++) {
            host.crossings += (long) (RegionSplitController.MAX_CROSSINGS_PER_TICK * 2 * RegionSplitController.EVAL_INTERVAL);
            host.run(controller, RegionSplitController.EVAL_INTERVAL);
        }

        assertTrue(controller.cuts().isEmpty());
        assertEquals(1, host.regionizer.regionCount(), "halves are merged back");
        assertTrue(controller.lastDecision().contains("crossed"), controller.lastDecision());
    }

    @Test
    void doesNotCutAgainDuringTheCooldownAfterARemoval() {
        FakeHost host = new FakeHost();
        RegionSplitController controller = controller(host);
        host.run(controller, RegionSplitController.EVAL_INTERVAL * (RegionSplitController.OVERLOAD_EVALS + 1));
        for (int eval = 0; eval < 3; eval++) {
            host.crossings += (long) (RegionSplitController.MAX_CROSSINGS_PER_TICK * 2 * RegionSplitController.EVAL_INTERVAL);
            host.run(controller, RegionSplitController.EVAL_INTERVAL);
        }
        host.heavy(40_000_000L);

        host.run(controller, RegionSplitController.COOLDOWN_TICKS);

        assertTrue(controller.cuts().isEmpty(), "a bad cut is not retried straight away");
    }

    @Test
    void removesTheCutWhenBothHalvesGoQuiet() {
        FakeHost host = new FakeHost();
        RegionSplitController controller = controller(host);
        host.run(controller, RegionSplitController.EVAL_INTERVAL * (RegionSplitController.OVERLOAD_EVALS + 1));
        assertEquals(1, controller.cuts().size());

        host.heavy(100_000L);
        host.run(controller, RegionSplitController.EVAL_INTERVAL * (RegionSplitController.QUIET_EVALS + 1));

        assertTrue(controller.cuts().isEmpty());
        assertEquals(1, host.regionizer.regionCount());
    }

    @Test
    void pausingRemovesCutsAndStopsNewOnes() {
        FakeHost host = new FakeHost();
        RegionSplitController controller = controller(host);
        host.run(controller, RegionSplitController.EVAL_INTERVAL * (RegionSplitController.OVERLOAD_EVALS + 1));
        assertEquals(1, controller.cuts().size());

        controller.setPaused(true);
        assertTrue(controller.cuts().isEmpty());
        assertEquals(1, host.regionizer.regionCount());

        host.heavy(40_000_000L);
        host.run(controller, 3000);
        assertTrue(controller.cuts().isEmpty());
        assertTrue(controller.paused());
        assertFalse(host.regionizer.hasCuts());
    }
}
