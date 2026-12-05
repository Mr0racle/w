package org.texboobcat.wcpu.region;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import org.texboobcat.wcpu.guard.RegionThreadContext;

/** Lets mod code ask whether a block entity read would be refused because another region is running. */
public final class ForeignBlockEntities {
    private ForeignBlockEntities() { }

    /** True on a region worker when {@code pos} belongs to a region other than the one it is running. */
    public static boolean inOtherRegion(Level level, BlockPos pos) {
        if (pos == null || !(level instanceof ServerLevel serverLevel) || !RegionWorkers.isWorkerThread()) {
            return false;
        }
        Region mine = RegionThreadContext.current();
        LevelRegionIndex index = mine == null ? null : RegionTracker.index(serverLevel);
        if (index == null) {
            return false;
        }
        Region owner = index.regionizer().regionForChunk(pos.getX() >> 4, pos.getZ() >> 4);
        return owner != null && owner != mine;
    }

    /** The id of the region owning {@code pos}, or {@link RegionMailbox#NO_REGION} if unknown. */
    public static int ownerId(Level level, BlockPos pos) {
        LevelRegionIndex index = level instanceof ServerLevel serverLevel
            ? RegionTracker.index(serverLevel) : null;
        Region owner = index == null ? null
            : index.regionizer().regionForChunk(pos.getX() >> 4, pos.getZ() >> 4);
        return owner == null ? RegionMailbox.NO_REGION : owner.id();
    }

    /**
     * The block entity at {@code pos} without the refusal a worker gets while that region runs: a
     * reference only, for code that hands work to the owner through a queue instead of touching it.
     */
    public static BlockEntity peek(Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return null;
        }
        ChunkAccess chunk = serverLevel.getChunkSource().getChunk(pos.getX() >> 4, pos.getZ() >> 4,
            ChunkStatus.FULL, false);
        return chunk instanceof LevelChunk levelChunk
            ? levelChunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK) : null;
    }

    /**
     * True on a region worker when {@code pos} belongs to another region that is ticking right now.
     * A read there is answered "no block entity" (see LevelMixin), which a mod can mistake for
     * "the block is gone"; callers that act on absence should skip this tick instead.
     */
    public static boolean busyForeign(Level level, BlockPos pos) {
        if (pos == null || !(level instanceof ServerLevel serverLevel) || !RegionWorkers.isWorkerThread()) {
            return false;
        }
        Region mine = RegionThreadContext.current();
        LevelRegionIndex index = mine == null ? null : RegionTracker.index(serverLevel);
        return index != null
            && index.ownedByBusyForeignRegion(mine, ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4));
    }
}
