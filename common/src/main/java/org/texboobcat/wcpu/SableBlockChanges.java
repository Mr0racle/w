package org.texboobcat.wcpu;

import com.mojang.logging.LogUtils;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.texboobcat.wcpu.region.RegionWorkers;

// Special rule "sable-colliders".
//
// Every block change makes Sable update its physics: the collider of the block and its six
// neighbours (one native call each), the mass of the sub-level, the plot bounds. All of that runs on
// whatever thread changed the block, so region workers do it at the same time as each other and
// as the main thread, on state that is not made for it; and a big structure being built or blown
// apart does thousands of them inside one tick.
//
// While the rule is on, a block change made by a region worker is not passed to Sable at once. It is
// remembered here, one entry per position (a position changed five times is updated once), and the
// main thread hands the entries to Sable at the start of its next physics step, a limited number
// per tick so a huge change is spread over several ticks. Sable is given the block's state as it is
// then, so the order of the changes does not matter and a block put back to what it was costs nothing.
// Block changes made on the main thread go to Sable immediately, as before.
public final class SableBlockChanges {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** How many block changes are passed to Sable in one tick. */
    private static final int PER_TICK = 4096;

    private record Pending(LevelChunk chunk, BlockState firstOld) {
    }

    private static final MethodHandle HANDLE = link();

    private static final Map<ServerLevel, ConcurrentMap<Long, Pending>> QUEUES =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static final AtomicLong DEFERRED = new AtomicLong();
    private static final AtomicLong APPLIED = new AtomicLong();
    private static final AtomicLong MERGED = new AtomicLong();
    private static volatile boolean failureReported;

    private SableBlockChanges() {
    }

    private static MethodHandle link() {
        try {
            Class<?> events = Class.forName("dev.ryanhcode.sable.SableCommonEvents", false,
                SableBlockChanges.class.getClassLoader());
            return MethodHandles.publicLookup().findStatic(events, "handleBlockChange", MethodType.methodType(
                void.class, ServerLevel.class, LevelChunk.class, int.class, int.class, int.class,
                BlockState.class, BlockState.class));
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (ReflectiveOperationException | LinkageError unexpected) {
            LOGGER.warn("wcpu: Sable's block change hook could not be linked; sable-colliders stays off ({})",
                unexpected.toString());
            return null;
        }
    }

    /** True if the change was taken over and Sable must not be told yet. */
    public static boolean defer(ServerLevel level, LevelChunk chunk, int x, int y, int z,
                                BlockState oldState) {
        if (HANDLE == null || !RegionWorkers.isWorkerThread()) {
            return false;
        }
        ConcurrentMap<Long, Pending> queue;
        synchronized (QUEUES) {
            queue = QUEUES.computeIfAbsent(level, ignored -> new ConcurrentHashMap<>());
        }
        if (queue.putIfAbsent(BlockPos.asLong(x, y, z), new Pending(chunk, oldState)) != null) {
            MERGED.incrementAndGet();
        }
        DEFERRED.incrementAndGet();
        return true;
    }

    /** Main thread, start of the level's physics step. */
    public static void drain(ServerLevel level) {
        ConcurrentMap<Long, Pending> queue;
        synchronized (QUEUES) {
            queue = QUEUES.get(level);
        }
        if (queue == null || queue.isEmpty() || HANDLE == null) {
            return;
        }
        int budget = PER_TICK;
        Iterator<Map.Entry<Long, Pending>> entries = queue.entrySet().iterator();
        while (budget > 0 && entries.hasNext()) {
            Map.Entry<Long, Pending> entry = entries.next();
            entries.remove();
            budget--;
            BlockPos pos = BlockPos.of(entry.getKey());
            Pending pending = entry.getValue();
            BlockState now = pending.chunk().getBlockState(pos);
            if (now == pending.firstOld()) {
                continue;
            }
            try {
                HANDLE.invokeExact(level, pending.chunk(), pos.getX(), pos.getY(), pos.getZ(),
                    pending.firstOld(), now);
                APPLIED.incrementAndGet();
            } catch (Throwable failure) {
                if (!failureReported) {
                    failureReported = true;
                    LOGGER.warn("wcpu: sable-colliders could not pass a block change to Sable", failure);
                }
            }
        }
    }

    public static long deferred() {
        return DEFERRED.get();
    }

    public static long applied() {
        return APPLIED.get();
    }

    public static long merged() {
        return MERGED.get();
    }
}
