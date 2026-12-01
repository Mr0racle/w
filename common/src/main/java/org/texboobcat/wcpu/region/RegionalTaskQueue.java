package org.texboobcat.wcpu.region;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.texboobcat.wcpu.guard.RegionThreadContext;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;

final class RegionalTaskQueue {

    private record Task(BlockPos pos, Runnable work) {
    }

    private final Queue<Task> pending = new ConcurrentLinkedQueue<>();

    void add(BlockPos pos, Runnable work) {
        this.pending.add(new Task(pos, work));
    }

    boolean isEmpty() {
        return this.pending.isEmpty();
    }

    // Returns how many tasks this call ran, which is the region's queue load for the tick.
    int drain(@Nullable Region current, AtomicReference<RegionOwnershipSnapshot> topology) {
        int remaining = this.pending.size();
        int ran = 0;
        while (remaining-- > 0) {
            Task task = this.pending.poll();
            if (task == null) {
                return ran;
            }
            RegionOwnershipSnapshot.Owner owner = topology.get().ownerForChunk(
                ChunkPos.asLong(task.pos().getX() >> 4, task.pos().getZ() >> 4));
            Integer ownerId = owner == null ? null : owner.regionId();
            if ((current == null && ownerId == null)
                || (current != null && ownerId != null && current.id() == ownerId)) {
                task.work().run();
                ran++;
            } else {
                this.pending.add(task);
            }
        }
        return ran;
    }

    void dispatch(Collection<Region> regions, String levelKey,
                  AtomicReference<RegionOwnershipSnapshot> topology, boolean parallel) {
        if (this.pending.isEmpty()) {
            return;
        }
        List<Runnable> tasks = new ArrayList<>(regions.size());
        for (Region region : regions) {
            tasks.add(() -> {
                RegionThreadContext.enter(region, levelKey, topology);
                try {
                    drain(region, topology);
                } finally {
                    RegionThreadContext.exit();
                }
            });
        }
        if (parallel) {
            RegionWorkers.runAllAndWait(tasks);
        } else {
            tasks.forEach(Runnable::run);
        }
        drain(null, topology);
    }
}
