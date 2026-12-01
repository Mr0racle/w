package org.texboobcat.wcpu.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.texboobcat.wcpu.Config;
import org.texboobcat.wcpu.PlatformHooks;
import org.texboobcat.wcpu.api.WcpuApi;
import org.texboobcat.wcpu.region.DeferredMainThreadWork;
import org.texboobcat.wcpu.region.CompatibilityTicks;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.MainThreadBoundaries;
import org.texboobcat.wcpu.region.PhaseStats;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionTracker;
import org.texboobcat.wcpu.region.RegionWorkers;
import org.texboobcat.wcpu.region.ThreadLocalRandomSource;
import org.texboobcat.wcpu.region.ThreadLocalBlockRandom;

import javax.annotation.Nullable;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

// Routes the block-entity phase of the level tick through regions.
//
// The serial fallback redirects only vanilla's iterator. The parallel path snapshots the same
// vanilla lists on the main thread, ticks each region's slice on its owning worker, then compacts
// removed tickers after every claimed region has handed its result back.
//
// The serial redirect remains disjoint from Lithium's shouldTickBlocksAt redirects.
// The parallel path performs the same loaded-chunk check directly and tolerates the null position
// used by Lithium's sleeping ticker delegate.
//
// Client levels are left alone: RegionTracker only holds server levels, so the
// redirect falls through to vanilla there.
@Mixin(Level.class)
public abstract class LevelMixin implements LevelRegionIndex.RegionalLevelAccess,
    ThreadLocalRandomSource.BlockRandomAccess {

    @Shadow
    @org.spongepowered.asm.mixin.Final
    @org.spongepowered.asm.mixin.Mutable
    protected net.minecraft.world.level.redstone.NeighborUpdater neighborUpdater;

    @Shadow
    @Final
    @Mutable
    public RandomSource random;

    @Shadow
    protected int randValue;

    @Unique
    private ThreadLocalBlockRandom wcpu$blockRandom;

    @Shadow
    @Final
    protected List<TickingBlockEntity> blockEntityTickers;

    @Shadow
    @Final
    private List<TickingBlockEntity> pendingBlockEntityTickers;

    @Shadow
    private boolean tickingBlockEntities;

    @Unique
    private int wcpu$regionalBlockEntityPasses;

    @Shadow
    protected abstract void tickBlockEntities();

    // Replaces Level.random with a per-thread generator.
    //
    // Vanilla's is a LegacyRandomSource: a bare mutable seed with no synchronisation.
    // Region workers draw from it constantly, so it has to be split before any of them run
    // concurrently. Done by swapping the field rather than by redirecting call sites, because the
    // field is public and read directly from hundreds of places across vanilla and every mod.
    @Inject(method = "<init>", at = @At("RETURN"))
    private void wcpu$installThreadLocalRandom(CallbackInfo ci) {
        if (Config.threadLocalRandom) {
            this.random = new ThreadLocalRandomSource();
        }
        this.wcpu$blockRandom = new ThreadLocalBlockRandom(this.randValue);
        wcpu$installThreadLocalNeighborUpdater();
    }

    @Override
    public int wcpu$nextBlockRandomBits() {
        return this.wcpu$blockRandom.nextBits();
    }

    @Inject(method = "getBlockRandomPos", at = @At("HEAD"), cancellable = true)
    private void wcpu$threadLocalBlockRandomPos(int x, int y, int z, int yMask,
                                                    CallbackInfoReturnable<BlockPos> cir) {
        int bits = wcpu$nextBlockRandomBits();
        cir.setReturnValue(new BlockPos(x + (bits & 15), y + (bits >> 16 & yMask),
            z + (bits >> 8 & 15)));
    }

    // Vanilla's profiler is stack-based and cannot be shared by region workers.
    @Inject(method = "getProfiler", at = @At("HEAD"), cancellable = true)
    private void wcpu$workerProfiler(CallbackInfoReturnable<ProfilerFiller> cir) {
        if (RegionWorkers.isWorkerThread()) {
            cir.setReturnValue(InactiveProfiler.INSTANCE);
        }
    }

    // hasChunkAt checks tickets, which can precede FULL availability. Probe both comparator
    // reads without loading, including the unguarded read behind a conductor.
    @Redirect(
        method = "updateNeighbourForOutputSignal",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)"
                + "Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState wcpu$skipUnloadedOutputSignalChunk(Level level, BlockPos pos) {
        if (!RegionWorkers.isWorkerThread()) {
            return level.getBlockState(pos);
        }
        ChunkAccess chunk = level.getChunkSource().getChunk(
            pos.getX() >> 4, pos.getZ() >> 4, ChunkStatus.FULL, false);
        return chunk == null ? Blocks.VOID_AIR.defaultBlockState() : chunk.getBlockState(pos);
    }

    // Answer before ServerChunkCache so compatibility mods cannot wrap an already-loaded worker
    // read in synchronous-load bookkeeping. The shared lower fast path remains for direct source
    // callers and owns the miss/degrade behavior in both cases.
    @Inject(
        method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)"
            + "Lnet/minecraft/world/level/chunk/ChunkAccess;",
        at = @At("HEAD"),
        cancellable = true)
    private void wcpu$directWorkerChunkRead(int x, int z, ChunkStatus status, boolean load,
                                                CallbackInfoReturnable<ChunkAccess> cir) {
        if (!Config.directWorkerChunkReads || !RegionWorkers.isWorkerThread()
            || !((Object) this instanceof ServerLevel level)) {
            return;
        }
        // Inside a block entity tick a missing chunk is not a reason to pause every region: the
        // tick is run again on the main thread, which loads the chunk as vanilla would.
        boolean retryOnMain = org.texboobcat.wcpu.region.CompatibilityTicks.inBlockEntityTick();
        ChunkAccess chunk = ((LevelRegionIndex.RegionalChunkAccess) level.getChunkSource())
            .wcpu$getChunkForWorker(x, z, status, load && !retryOnMain);
        if (chunk == null && load) {
            throw retryOnMain
                ? new org.texboobcat.wcpu.region.MainThreadRetry()
                : new org.texboobcat.wcpu.region.ChunkUnavailableException();
        }
        cir.setReturnValue(chunk);
    }

    // Vanilla deliberately returns null off-thread; region workers can read loaded chunks safely.
    @Inject(method = "getBlockEntity", at = @At("HEAD"), cancellable = true)
    private void wcpu$workerBlockEntityRead(BlockPos pos,
                                                CallbackInfoReturnable<BlockEntity> cir) {
        if (!((Object) this instanceof ServerLevel level)) {
            return;
        }
        if (!RegionWorkers.isWorkerThread()) {
            if (Config.asyncRegionLoops) {
                LevelRegionIndex index = RegionTracker.index(level);
                if (index != null) {
                    index.leaseChunk(net.minecraft.world.level.ChunkPos.asLong(
                        pos.getX() >> 4, pos.getZ() >> 4));
                }
            }
            return;
        }
        boolean unavailable = level.isOutsideBuildHeight(pos) || wcpu$foreignRegionBusy(level, pos);
        cir.setReturnValue(unavailable ? null : wcpu$workerBlockEntity(level, pos));
    }

    // Vanilla loads an unloaded chunk here. Inside a block entity tick that is answered by running
    // the tick on the main thread instead ("no block entity" would read as "the block is gone" to
    // mods such as Create); elsewhere an unloaded chunk still answers "none".
    @Unique
    @Nullable
    private static BlockEntity wcpu$workerBlockEntity(ServerLevel level, BlockPos pos) {
        ChunkAccess chunk = level.getChunkSource().getChunk(
            pos.getX() >> 4, pos.getZ() >> 4, ChunkStatus.FULL, false);
        if (chunk == null && org.texboobcat.wcpu.region.CompatibilityTicks.inBlockEntityTick()) {
            throw new org.texboobcat.wcpu.region.MainThreadRetry();
        }
        return chunk instanceof LevelChunk levelChunk
            ? levelChunk.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE)
            : null;
    }

    // A block entity is only safe to touch from the region that ticks it. When a worker reaches
    // into another region that is running right now (a world item meeting a Sable plot's belt),
    // the two would change the same lists at once, so the entity is reported as absent.
    @Unique
    private static boolean wcpu$foreignRegionBusy(ServerLevel level, BlockPos pos) {
        org.texboobcat.wcpu.region.Region mine = org.texboobcat.wcpu.guard.RegionThreadContext.current();
        LevelRegionIndex index = mine == null ? null : RegionTracker.index(level);
        if (index != null && index.ownedByBusyForeignRegion(mine,
                net.minecraft.world.level.ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4))) {
            RegionTracker.foreignBlockEntityRefused();
            org.texboobcat.wcpu.region.ForeignAccessStats.record(level, pos);
            return true;
        }
        return false;
    }

    // Main-thread spatial writes wait only for the region containing the target block.
    @Inject(
        method = "setBlock(Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;II)Z",
        at = @At("HEAD"))
    private void wcpu$leaseMainThreadBlockWrite(BlockPos pos, BlockState state, int flags,
                                                    int recursionLeft,
                                                    CallbackInfoReturnable<Boolean> cir) {
        if (!Config.asyncRegionLoops || RegionWorkers.isWorkerThread()
            || !((Object) this instanceof ServerLevel level)) {
            return;
        }
        LevelRegionIndex index = RegionTracker.index(level);
        if (index != null) {
            index.leaseChunk(net.minecraft.world.level.ChunkPos.asLong(
                pos.getX() >> 4, pos.getZ() >> 4));
        }
    }

    // region-split: the two halves of a cut region sit side by side with no buffer, so a block write
    // from one half into the other would change a chunk its worker is not allowed to touch. The write
    // is handed to the main thread instead; the caller is told it succeeded. Counted in /wcpu split.
    @Inject(
        method = "setBlock(Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;II)Z",
        at = @At("HEAD"), cancellable = true)
    private void wcpu$deferSeamBlockWrite(BlockPos pos, BlockState state, int flags,
                                          int recursionLeft, CallbackInfoReturnable<Boolean> cir) {
        if (!RegionWorkers.isWorkerThread() || !((Object) this instanceof ServerLevel level)) {
            return;
        }
        LevelRegionIndex index = RegionTracker.index(level);
        Region mine = org.texboobcat.wcpu.guard.RegionThreadContext.current();
        if (index == null || mine == null || !index.split().isSibling(mine,
                net.minecraft.world.level.ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4))) {
            return;
        }
        BlockPos target = pos.immutable();
        org.texboobcat.wcpu.region.SplitStats.deferredWrite();
        DeferredMainThreadWork.defer(MainThreadBoundaries.Boundary.CROSS_REGION_WRITES,
            () -> level.setBlock(target, state, flags, recursionLeft));
        cir.setReturnValue(true);
    }

    @Inject(method = "addBlockEntityTicker", at = @At("HEAD"), cancellable = true)
    private void wcpu$deferNewTicker(TickingBlockEntity ticker, CallbackInfo ci) {
        if (!RegionWorkers.isWorkerThread()) {
            wcpu$leaseTicker(ticker);
            return;
        }
        Level self = (Level) (Object) this;
        DeferredMainThreadWork.defer(
            MainThreadBoundaries.Boundary.BLOCK_ENTITY_REGISTRATION,
            () -> self.addBlockEntityTicker(ticker));
        ci.cancel();
    }

    @Unique
    private void wcpu$leaseTicker(TickingBlockEntity ticker) {
        if (Config.asyncRegionLoops && ticker.getPos() != null) {
            wcpu$leasePos(ticker.getPos());
        }
    }

    @Override
    public void wcpu$leasePos(BlockPos pos) {
        if ((Object) this instanceof ServerLevel level) {
            LevelRegionIndex index = RegionTracker.index(level);
            if (index != null) {
                index.leaseChunk(net.minecraft.world.level.ChunkPos.asLong(
                    pos.getX() >> 4, pos.getZ() >> 4));
            }
        }
    }

    @Override
    public void wcpu$runVanillaBlockEntityPass() {
        PhaseStats.measure(PhaseStats.Phase.BLOCK_ENTITIES, this::tickBlockEntities);
    }

    @Override
    public Map<Integer, List<TickingBlockEntity>> wcpu$prepareRegionalBlockEntities(
        LevelRegionIndex index) {
        this.wcpu$regionalBlockEntityPasses++;
        this.tickingBlockEntities = true;
        PlatformHooks.drainFreshBlockEntities((Level) (Object) this, blockEntity -> {
            if (!blockEntity.isRemoved() && blockEntity.hasLevel()) {
                if (Config.asyncRegionLoops) {
                    wcpu$leasePos(blockEntity.getBlockPos());
                }
                PlatformHooks.onBlockEntityLoad(blockEntity);
            }
        });
        if (!this.pendingBlockEntityTickers.isEmpty()) {
            this.blockEntityTickers.addAll(this.pendingBlockEntityTickers);
            this.pendingBlockEntityTickers.clear();
        }
        return index.snapshotBlockEntityTickers(this.blockEntityTickers);
    }

    @Override
    public void wcpu$tickRegionalBlockEntities(@Nullable Region region,
                                                   List<TickingBlockEntity> tickers) {
        Level self = (Level) (Object) this;
        long start = System.nanoTime();
        long phaseStart = PhaseStats.begin(PhaseStats.Phase.BLOCK_ENTITIES);
        try {
            boolean runsNormally = self.tickRateManager().runsNormally();
            for (TickingBlockEntity ticker : tickers) {
                BlockPos pos = ticker.getPos();
                boolean eligible = !ticker.isRemoved() && runsNormally && pos != null
                    && self.shouldTickBlocksAt(pos);
                if (eligible) {
                    wcpu$tickBlockEntity(self, ticker, pos);
                }
            }
        } catch (Throwable failure) {
            PhaseStats.failed(PhaseStats.Phase.BLOCK_ENTITIES);
            throw failure;
        } finally {
            PhaseStats.end(PhaseStats.Phase.BLOCK_ENTITIES, phaseStart);
            if (region != null) {
                region.recordBlockEntityTick(System.nanoTime() - start);
            }
        }
    }

    @Unique
    private static void wcpu$tickBlockEntity(Level level, TickingBlockEntity ticker,
                                                   BlockPos pos) {
        BlockEntity blockEntity = RegionWorkers.isWorkerThread()
            || WcpuApi.hasMainThreadBlockEntityTypes() ? level.getBlockEntity(pos) : null;
        if (blockEntity != null && CompatibilityTicks.deferBlockEntity(
                blockEntity.getType(), () -> wcpu$tickBlockEntity(level, ticker, pos))) {
            return;
        }
        if (!ticker.isRemoved() && level.tickRateManager().runsNormally()
            && level.shouldTickBlocksAt(pos)) {
            if (blockEntity == null) {
                ticker.tick();
            } else {
                CompatibilityTicks.tickBlockEntity(blockEntity.getType(), ticker::tick);
            }
        }
    }

    @Override
    public void wcpu$finishRegionalBlockEntities() {
        if (--this.wcpu$regionalBlockEntityPasses > 0) {
            return;
        }
        this.wcpu$regionalBlockEntityPasses = 0;
        this.blockEntityTickers.removeIf(TickingBlockEntity::isRemoved);
        this.tickingBlockEntities = false;
    }

    // Gives each thread its own neighbor-update walker.
    //
    // Vanilla's is one per level and holds a pending-update stack, which an entity tick reaches
    // whenever a mob steps on a pressure plate. Two workers walking the same stack dereference an
    // entry the other already popped.
    //
    // Left alone if another mod has replaced the updater with something that is not vanilla's,
    // since guessing at a third party's threading model is worse than not touching it.
    private void wcpu$installThreadLocalNeighborUpdater() {
        if (!Config.threadLocalRandom) {
            return;
        }
        if (!(this.neighborUpdater instanceof net.minecraft.world.level.redstone.CollectingNeighborUpdater existing)) {
            return;
        }
        int maxChained =
            ((CollectingNeighborUpdaterAccessor) existing).wcpu$getMaxChainedNeighborUpdates();
        this.neighborUpdater = new org.texboobcat.wcpu.region.ThreadLocalNeighborUpdater(
            (net.minecraft.world.level.Level) (Object) this, maxChained);
    }

    @Redirect(
        method = "tickBlockEntities",
        at = @At(
            value = "INVOKE",
            target = "Ljava/util/List;iterator()Ljava/util/Iterator;"))
    private Iterator<TickingBlockEntity> wcpu$orderTickersByRegion(List<TickingBlockEntity> tickers) {
        if (Config.regionsEnabled && Config.scopedBlockEntityTicking
            && (Object) this instanceof ServerLevel serverLevel) {
            LevelRegionIndex index = RegionTracker.index(serverLevel);
            if (index != null) {
                return index.orderBlockEntityTickers(tickers);
            }
        }
        return tickers.iterator();
    }
}
