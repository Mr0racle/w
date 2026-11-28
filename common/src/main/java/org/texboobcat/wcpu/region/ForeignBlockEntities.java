package org.texboobcat.wcpu.region;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.texboobcat.wcpu.guard.RegionThreadContext;

/** Lets mod code ask whether a block entity read would be refused because another region is running. */
public final class ForeignBlockEntities {
    private ForeignBlockEntities() { }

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
