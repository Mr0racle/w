package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.longs.Long2LongMap;

// The level-side view the split controller works against; see RegionSplitController.Host.
final class RegionSplitHost implements RegionSplitController.Host {

    private final LevelRegionIndex index;

    RegionSplitHost(LevelRegionIndex index) {
        this.index = index;
    }

    @Override
    public long serverTick() {
        return this.index.splitServerTick();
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
