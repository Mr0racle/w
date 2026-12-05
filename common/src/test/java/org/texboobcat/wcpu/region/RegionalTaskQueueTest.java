package org.texboobcat.wcpu.region;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RegionalTaskQueueTest {

    @Test
    void dispatchesOnlyToTheCurrentOwner() {
        RegionalTaskQueue queue = new RegionalTaskQueue();
        Region first = new Region(1, 2);
        Region second = new Region(2, 2);
        BlockPos firstPos = new BlockPos(0, 64, 0);
        BlockPos secondPos = new BlockPos(64, 64, 0);
        BlockPos unownedPos = new BlockPos(128, 64, 0);
        List<String> ran = new ArrayList<>();

        queue.add(0, firstPos, () -> ran.add("first"));
        queue.add(0, secondPos, () -> ran.add("second"));
        queue.add(0, unownedPos, () -> ran.add("unowned"));

        java.util.function.Function<BlockPos, Region> ownerAt = pos ->
            pos.equals(firstPos) ? first : pos.equals(secondPos) ? second : null;
        queue.drain(first, ownerAt);
        assertEquals(List.of("first"), ran);
        queue.drain(null, ownerAt);
        assertEquals(List.of("first", "unowned"), ran);
        queue.drain(second, ownerAt);
        assertEquals(List.of("first", "unowned", "second"), ran);
    }

    @Test
    void tasksRunInSenderOrderNotArrivalOrder() {
        RegionalTaskQueue queue = new RegionalTaskQueue();
        Region owner = new Region(1, 2);
        BlockPos pos = new BlockPos(0, 64, 0);
        List<String> ran = new ArrayList<>();

        queue.add(5, pos, () -> ran.add("from 5"));
        queue.add(2, pos, () -> ran.add("from 2"));

        queue.drain(owner, p -> owner);
        assertEquals(List.of("from 2", "from 5"), ran);
    }
}
