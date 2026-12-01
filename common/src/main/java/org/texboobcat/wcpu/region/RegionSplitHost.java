package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.longs.Long2LongMap;

// The level-side view the split controller works against; see RegionSplitController.Host.
final class RegionSplitHost implements RegionSplitController.Host {

    private final LevelRegionIndex index;

    private RegionSplitController controller;

    RegionSplitHost(LevelRegionIndex index) {
        this.index = index;
    }

    // Once per level tick, on the main thread. Does nothing unless the rule is on.
    void tick() {
        if (!org.texboobcat.wcpu.SpecialRules.enabled(org.texboobcat.wcpu.SpecialRules.REGION_SPLIT_ID)) {
            return;
        }
        if (this.controller == null) {
            this.controller = new RegionSplitController(this, new SplitPlanner());
        }
        this.controller.tick();
    }

    RegionSplitController controller() {
        return this.controller;
    }

    @Override
    public long serverTick() {
        return this.index.serverTick();
    }

    @Override
    public Regionizer regionizer() {
        return this.index.regionizer();
    }

    @Override
    public int lanes() {
        return RegionWorkers.poolSize();
    }

    @Override
    public long crossings() {
        return SplitStats.crossings();
    }

    @Override
    public Long2LongMap sectionCosts(Region region) {
        return this.index.splitSectionCosts(region);
    }

    @Override
    public void atBarrier(Runnable action) {
        this.index.splitBarrier(action);
    }
}
