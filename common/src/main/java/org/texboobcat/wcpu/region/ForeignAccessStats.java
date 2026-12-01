package org.texboobcat.wcpu.region;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

// Which block-entity types a worker was refused in another running region, so a high refusal
// count can be traced to the blocks involved instead of guessed at.
public final class ForeignAccessStats {

    private static final Map<String, LongAdder> BY_TYPE = new ConcurrentHashMap<>();

    private static final org.slf4j.Logger LOGGER =
        org.slf4j.LoggerFactory.getLogger(ForeignAccessStats.class);
    private static final LongAdder RACE_SKIPS = new LongAdder();

    private ForeignAccessStats() {
    }

    /**
     * Runs a read-only walk of an entity section list. A list changed by another thread under the
     * iterator throws; the walk then simply stops for this query, which only means a few entities
     * are not seen for one tick, instead of failing a player tick or degrading the whole server.
     */
    static void tolerantWalk(Runnable walk) {
        try {
            walk.run();
        } catch (java.util.ConcurrentModificationException raced) {
            long total = RACE_SKIPS.sum() + 1;
            RACE_SKIPS.increment();
            if (total == 1 || total % 1000 == 0) {
                LOGGER.warn("wcpu: an entity list changed during a read on thread '{}'; the query"
                    + " was cut short ({} so far)", Thread.currentThread().getName(), total);
            }
        }
    }

    // Only a refused access is counted, so this remains a cold path.
    private static boolean isSibling(Region mine, RegionOwnershipSnapshot topology, long chunkPos) {
        return topology.isSibling(mine.id(), chunkPos);
    }

    /** Whether another region owning the chunk is ticking its block entities right now. */
    static boolean busyForeign(Region mine, RegionOwnershipSnapshot topology, long chunkPos) {
        RegionOwnershipSnapshot.Owner owner = topology.ownerForChunk(chunkPos);
        boolean busy = owner != null && owner.regionId() != mine.id()
            && owner.state().inBlockEntityPhase();
        if (busy && isSibling(mine, topology, chunkPos)) {
            SplitStats.refusedBlockEntity();
        }
        return busy;
    }

    /** Waits, without limit, for the region to stop running; does nothing for an unknown one. */
    static void awaitOwner(Region owner,
                           it.unimi.dsi.fastutil.ints.Int2ObjectMap<RegionTickState> states) {
        RegionTickState state = owner == null ? null : states.get(owner.id());
        if (state != null) {
            state.awaitIdle();
        }
    }

    /** Waits up to a timeout for the region to stop running; true if it is idle (or unknown). */
    static boolean awaitOwner(Region owner,
                              it.unimi.dsi.fastutil.ints.Int2ObjectMap<RegionTickState> states,
                              long timeoutNanos) {
        RegionTickState state = owner == null ? null : states.get(owner.id());
        return state == null || state.awaitIdle(timeoutNanos);
    }

    /**
     * Whether a worker must not walk the entity sections of a cell: it belongs to another region
     * that is running right now, and that region's workers add and remove entities in those lists.
     * A world entity asking for neighbours through a Sable plot reaches such a cell.
     */
    static boolean cellBusyForeign(Region mine, RegionOwnershipSnapshot topology, long cell) {
        RegionOwnershipSnapshot.Owner owner = topology.ownerForSection(cell);
        if (owner != null && owner.regionId() != mine.id() && owner.state().isInFlight()) {
            if (topology.isSiblingSection(mine.id(), cell)) {
                SplitStats.skippedEntityRead();
            }
            RegionTracker.foreignBlockEntityRefused();
            BY_TYPE.computeIfAbsent("entity sections", key -> new LongAdder()).increment();
            return true;
        }
        return false;
    }

    /** Counts one refusal against the type of the block entity that was asked for. */
    public static void record(ServerLevel level, BlockPos pos) {
        ChunkAccess chunk = level.getChunkSource().getChunk(pos.getX() >> 4, pos.getZ() >> 4,
            ChunkStatus.FULL, false);
        String type = "none";
        if (chunk instanceof LevelChunk levelChunk) {
            var blockEntity = levelChunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
            if (blockEntity != null) {
                type = String.valueOf(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType()));
            }
        }
        BY_TYPE.computeIfAbsent(type, key -> new LongAdder()).increment();
    }

    /** The most refused types, most first, as "type count". */
    public static List<String> top(int limit) {
        List<Map.Entry<String, LongAdder>> entries = new ArrayList<>(BY_TYPE.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()));
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, LongAdder> entry : entries.subList(0, Math.min(limit, entries.size()))) {
            lines.add(entry.getKey() + " " + entry.getValue().sum());
        }
        return lines;
    }

    /** Entity-list reads cut short because another thread changed the list. */
    public static long raceSkips() {
        return RACE_SKIPS.sum();
    }

    public static void reset() {
        RACE_SKIPS.reset();
        BY_TYPE.clear();
    }
}
