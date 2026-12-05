package org.texboobcat.wcpu.region;

import net.minecraft.core.BlockPos;
import org.texboobcat.wcpu.guard.RegionThreadContext;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;

final class RegionalTaskQueue {

    private record Task(BlockPos pos, Runnable work) {
    }

    private final RegionMailbox<Task> mailbox = new RegionMailbox<>();

    void add(int sender, BlockPos pos, Runnable work) {
        this.mailbox.post(sender, new Task(pos, work));
    }

    boolean isEmpty() {
        return this.mailbox.isEmpty();
    }

    // Returns how many tasks this call ran, which is the region's queue load for the tick.
    int drain(@Nullable Region current, Function<BlockPos, Region> ownerAt) {
        return this.mailbox.deliver(task -> ownedBy(current, ownerAt.apply(task.pos())),
            task -> task.work().run());
    }

    private static boolean ownedBy(@Nullable Region current, @Nullable Region owner) {
        if (current == null) {
            return owner == null;
        }
        return owner != null && current.id() == owner.id();
    }

    void dispatch(Collection<Region> regions, String levelKey,
                  Function<BlockPos, Region> ownerAt, boolean parallel) {
        if (this.mailbox.isEmpty()) {
            return;
        }
        List<Runnable> tasks = new ArrayList<>(regions.size());
        for (Region region : regions) {
            tasks.add(() -> {
                RegionThreadContext.enter(region, levelKey);
                try {
                    drain(region, ownerAt);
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
        drain(null, ownerAt);
    }
}
