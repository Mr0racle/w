package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.longs.Long2LongMap;

// The level-side view the split controller works against; see RegionSplitController.Host.
public final class RegionSplitHost implements RegionSplitController.Host {

    private final LevelRegionIndex index;
    private final java.util.function.IntFunction<RegionTickState> states;

    private RegionSplitController controller;
    // Region id -> ids of the regions it touches across a cut. Empty while there are no cuts.
    private volatile it.unimi.dsi.fastutil.ints.Int2ObjectMap<it.unimi.dsi.fastutil.ints.IntSet> siblings =
        it.unimi.dsi.fastutil.ints.Int2ObjectMaps.emptyMap();

    RegionSplitHost(LevelRegionIndex index, java.util.function.IntFunction<RegionTickState> states) {
        this.index = index;
        this.states = states;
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

    public RegionSplitController controller() {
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
        return RegionSplitSupport.sectionCosts(this.index.level(), this.index.regionizer(), region,
            this.states.apply(region.id()));
    }

    @Override
    public void atBarrier(Runnable action) {
        MainThreadBoundaries.measure(MainThreadBoundaries.Boundary.TOPOLOGY_BARRIER,
            MainThreadBoundaries.globalSource(this.index.levelKey()), () -> {
                this.index.runAtSplitBarrier(action);
                refreshSiblings();
            });
    }

    void refreshSiblings() {
        this.siblings = RegionSplitSupport.siblingMap(this.index.regionizer());
    }

    // Whether the chunk belongs to a region that touches mine across a cut. Safe from workers.
    public boolean isSibling(Region mine, long chunkPos) {
        return RegionSplitSupport.isSibling(this.siblings, this.index.regionizer(), mine, chunkPos);
    }
}
