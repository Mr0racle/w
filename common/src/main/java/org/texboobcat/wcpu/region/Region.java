package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;

// A connected component of entity-ticking sections.
//
// A region records its sections, tick state, timing, and latest worker thread.
//
// Contains no Minecraft types.
public final class Region {

    private final int id;
    private final int sectionShift;
    private final LongSet sections = new LongOpenHashSet();
    private final LongSet sectionsView = LongSets.unmodifiable(this.sections);

    private volatile long lastTickNanos;
    private final HeavyRegionLog.Tracker heavy = new HeavyRegionLog.Tracker();
    private volatile long lastBlockEntityNanos;

    // Smoothed per-phase CPU load (entities, block entities, scheduled ticks, queue, CPU share).
    // Read by the scheduling planner. RegionThrottle still decides divisors from costNanos().
    private final RegionLoad load = new RegionLoad();
    private volatile int lastWorkerIndex = -1;
    private volatile String lastThreadName = "not run";

    // Tick every divisor-th server tick. 1 means every tick.
    //
    // This is the isolation mechanism. A region whose work does not fit in the server's budget
    // is ticked less often rather than being allowed to push the whole tick over 50 ms, so it runs
    // in slow motion while every other region keeps its full rate. Set by RegionThrottle
    // from measured cost, once per level tick, before any subsystem runs.
    private volatile int tickDivisor = 1;
    // A throttled region runs keep of every tickDivisor member slices on each tick: rate keep/tickDivisor.
    private volatile int keep = 1;
    // Relaxation bookkeeping, owned by RegionThrottle (main thread only).
    // Rung an admin pinned this region to (/wcpu throttle), or -1. Overrides the adaptive policy.
    private volatile int forcedRung = -1;
    // Worker an admin chose for this region, or -1. Such a region is never grouped with others.
    private volatile int pinnedWorker = -1;
    private int relaxTarget = -1;
    private int relaxStreak;

    // Offset within the divisor cycle, so throttled regions do not all land on the same tick.
    //
    // Without it, several regions throttled to 1/4 would every fourth tick all fire together
    // and reproduce the very spike the throttle exists to remove.
    private volatile int phase;

    // Cost estimate: scheduled/chunk/entity work plus block-entity work for one full tick.
    private volatile long costNanos;
    // The same estimate averaged over about a second, so a short spike barely moves it.
    private volatile long slowCostNanos;

    public Region(int id, int sectionShift) {
        this.id = id;
        this.sectionShift = sectionShift;
    }

    public int id() {
        return this.id;
    }

    public int sectionCount() {
        return this.sections.size();
    }

    /** Upper bound on the chunks the region covers: its sections at full size. */
    public int chunkSpan() {
        return this.sections.size() << (2 * this.sectionShift);
    }

    // Live, read-only view. The regionizer owns mutation.
    public LongSet sections() {
        return this.sectionsView;
    }

    void addSection(long section) {
        this.sections.add(section);
    }

    void removeSection(long section) {
        this.sections.remove(section);
    }

    void addAllSections(LongSet other) {
        this.sections.addAll(other);
    }

    public boolean ownsSection(long section) {
        return this.sections.contains(section);
    }

    public boolean ownsChunk(int chunkX, int chunkZ) {
        return this.sections.contains(RegionSectionPos.fromChunk(chunkX, chunkZ, this.sectionShift));
    }

    public boolean ownsChunkLong(long chunkPos) {
        return this.sections.contains(RegionSectionPos.fromChunkLong(chunkPos, this.sectionShift));
    }

    public void recordTick(long nanos) {
        this.lastTickNanos = nanos;
        this.load.add(RegionLoad.Metric.TICK, nanos);
        if (this.heavy.observe(System.nanoTime(), (long) (nanos * this.slowdown()))) {
            HeavyRegionLog.report(this, this.heavy.averageMillis());
        }
    }

    public RegionLoad load() {
        return this.load;
    }

    public long lastTickNanos() {
        return this.lastTickNanos;
    }

    // Kept separate from the entity figure so the two costs stay distinguishable.
    public void recordBlockEntityTick(long nanos) {
        this.lastBlockEntityNanos = nanos;
        // TICK is the whole region (entities + block entities), the same total the throttle uses.
        this.load.add(RegionLoad.Metric.BLOCK_ENTITY, nanos);
        this.load.add(RegionLoad.Metric.TICK, nanos);
    }

    public long lastBlockEntityNanos() {
        return this.lastBlockEntityNanos;
    }

    public void recordExecutionThread(String threadName, int workerIndex) {
        this.lastThreadName = threadName;
        this.lastWorkerIndex = workerIndex;
    }

    public String lastThreadName() {
        return this.lastThreadName;
    }

    public int lastWorkerIndex() {
        return this.lastWorkerIndex;
    }

    // ---- throttling ---------------------------------------------------------------------------

    // Denominator of the tick rate: the region runs keep/tickDivisor of its members per tick.
    public int tickDivisor() {
        return this.tickDivisor;
    }

    public int keep() {
        return this.keep;
    }

    public boolean throttled() {
        return this.keep < this.tickDivisor;
    }

    // How many times slower than normal the region's members advance (1.0 = unthrottled).
    public double slowdown() {
        return (double) this.tickDivisor / Math.max(1, this.keep);
    }

    // Whole-number slowdown for displays that only understand "1/N".
    public int displayDivisor() {
        return Math.max(1, (int) Math.ceil(slowdown()));
    }

    public String rateLabel() {
        return this.keep + "/" + this.tickDivisor;
    }

    public double rateTps() {
        return 20.0 * this.keep / this.tickDivisor;
    }

    public void setTickDivisor(int divisor) {
        setRate(1, divisor);
    }

    public void setRate(int keepSlices, int divisor) {
        if (divisor != this.tickDivisor || keepSlices != this.keep) {
            this.keep = keepSlices;
            this.tickDivisor = divisor;
            // Re-derive the phase from the id so regions with the same divisor spread across the
            // cycle deterministically, rather than all firing on the same tick.
            this.phase = divisor <= 1 ? 0 : Math.floorMod(this.id * 2654435761L, divisor);
        }
    }

    public int pinnedWorker() {
        return this.pinnedWorker;
    }

    public void setPinnedWorker(int worker) {
        this.pinnedWorker = worker;
    }

    public int forcedRung() {
        return this.forcedRung;
    }

    public void setForcedRung(int rung) {
        this.forcedRung = rung;
    }

    public int relaxTarget() {
        return this.relaxTarget;
    }

    public int relaxStreak() {
        return this.relaxStreak;
    }

    public void setRelax(int target, int streak) {
        this.relaxTarget = target;
        this.relaxStreak = streak;
    }

    // Which slice of this region's work runs on this tick.
    //
    // A throttled region ticks a 1/divisor share of its members every tick rather than
    // all of them every divisor-th tick. Each member still advances at exactly
    // 20/divisor TPS at the same slow rate, but the cost is spread evenly instead of
    // arriving as one spike.
    //
    // Returns the slice index, or -1 when the region is unthrottled and everything runs
    public int sliceOn(long serverTick) {
        return !throttled() ? -1 : Math.floorMod(serverTick + this.phase, this.tickDivisor);
    }

    // Whether a member with this stable key belongs to the slice running on this tick.
    public boolean memberInSlice(int memberKey, int slice) {
        return slice < 0 || Math.floorMod(memberKey - slice, this.tickDivisor) < this.keep;
    }

    public int phase() {
        return this.phase;
    }

    // Measured cost of one full tick of this region, used to choose the divisor.
    public long costNanos() {
        return this.costNanos;
    }

    public long slowCostNanos() {
        return this.slowCostNanos;
    }

    public void updateCost(long entityNanos, long blockEntityNanos) {
        long observed = entityNanos + blockEntityNanos;
        // Exponential moving average: a single expensive tick should nudge the divisor, not swing
        // it, or the throttle oscillates and the region visibly stutters.
        this.costNanos = this.costNanos == 0 ? observed : (this.costNanos * 3 + observed) / 4;
        this.slowCostNanos = this.slowCostNanos == 0 ? observed
            : this.slowCostNanos + (observed - this.slowCostNanos) / 20;
    }

    @Override
    public String toString() {
        return "Region#" + this.id + "{sections=" + this.sections.size() + "}";
    }
}
