package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.texboobcat.wcpu.guard.RegionThreadContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionalTaskQueueTest {

    @Test
    void dispatchesOnlyToTheCurrentOwnerAndBindsThePublishedSnapshot() {
        Regionizer regionizer = new Regionizer(2, 2, RegionizerListener.NOOP);
        regionizer.queueAddChunk(0, 0);
        regionizer.queueAddChunk(32, 0);
        regionizer.update();

        Int2ObjectOpenHashMap<RegionTickState> states = new Int2ObjectOpenHashMap<>();
        for (Region region : regionizer.regions()) {
            states.put(region.id(), new RegionTickState(region.id()));
        }
        AtomicReference<RegionOwnershipSnapshot> topology = new AtomicReference<>(
            RegionOwnershipSnapshot.capture(1L, regionizer, states));
        Region first = regionizer.regionForChunk(0, 0);
        Region second = regionizer.regionForChunk(32, 0);
        BlockPos firstPos = new BlockPos(0, 64, 0);
        BlockPos secondPos = new BlockPos(32 << 4, 64, 0);
        BlockPos unownedPos = new BlockPos(64 << 4, 64, 0);
        List<String> ran = new ArrayList<>();

        RegionalTaskQueue queue = new RegionalTaskQueue();
        queue.add(firstPos, () -> {
            RegionThreadContext.Binding binding = RegionThreadContext.currentBinding();
            assertNotNull(binding);
            assertSame(topology, binding.topology());
            assertEquals(first.id(), binding.region().id());
            assertTrue(binding.snapshot().ownsChunk(first.id(),
                net.minecraft.world.level.ChunkPos.asLong(0, 0)));
            ran.add("first");
        });
        queue.add(secondPos, () -> {
            RegionThreadContext.Binding binding = RegionThreadContext.currentBinding();
            assertNotNull(binding);
            assertSame(topology, binding.topology());
            assertEquals(second.id(), binding.region().id());
            assertTrue(binding.snapshot().ownsChunk(second.id(),
                net.minecraft.world.level.ChunkPos.asLong(32, 0)));
            ran.add("second");
        });
        queue.add(unownedPos, () -> {
            assertNull(RegionThreadContext.currentBinding());
            ran.add("unowned");
        });

        queue.dispatch(regionizer.regions(), "minecraft:overworld", topology, false);

        assertEquals(3, ran.size());
        assertTrue(ran.containsAll(List.of("first", "second", "unowned")));
    }
}