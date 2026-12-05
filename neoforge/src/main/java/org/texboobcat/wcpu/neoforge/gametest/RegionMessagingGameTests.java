package org.texboobcat.wcpu.neoforge.gametest;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.texboobcat.wcpu.api.WcpuApi;
import org.texboobcat.wcpu.guard.RegionThreadContext;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionTracker;
import org.texboobcat.wcpu.region.RegionWorkers;

// executeOnRegion between two real regions: work sent from region A's worker thread and from the
// main thread to a position in region B must run exactly once, on B's thread, and each sender's
// work must run in the order it was sent.
@GameTestHolder("minecraft")
@PrefixGameTestTemplate(false)
public final class RegionMessagingGameTests {

    private static final int APART = 160;
    private static final int EACH = 100;

    private RegionMessagingGameTests() {
    }

    @GameTest(template = "bastion/blocks/air", timeoutTicks = 400)
    public static void executeOnRegionRunsOnceOnTheOwnerInSenderOrder(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        LevelRegionIndex index = RegionTracker.index(level);
        helper.assertTrue(index != null, "test level has no region index");
        BlockPos posA = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockPos posB = posA.offset(APART, 0, 0);
        ConcurrentLinkedQueue<String> ran = new ConcurrentLinkedQueue<>();
        AtomicInteger notOnOwner = new AtomicInteger();

        helper.startSequence()
            .thenExecute(() -> {
                load(level, posA);
                load(level, posB);
            })
            .thenWaitUntil(() -> {
                Region a = index.regionForChunk(new ChunkPos(posA));
                Region b = index.regionForChunk(new ChunkPos(posB));
                helper.assertTrue(a != null && b != null && a != b,
                    "the two positions are not in separate regions yet");
            })
            .thenExecute(() -> {
                Region a = index.regionForChunk(new ChunkPos(posA));
                for (int n = 0; n < EACH; n++) {
                    post(level, posB, ran, notOnOwner, "main-" + n);
                }
                Runnable fromRegionA = () -> {
                    RegionThreadContext.enter(a, index.levelKey());
                    try {
                        for (int n = 0; n < EACH; n++) {
                            post(level, posB, ran, notOnOwner, "regionA-" + n);
                        }
                    } finally {
                        RegionThreadContext.exit();
                    }
                };
                RegionWorkers.runAllAndWait(List.of(fromRegionA, () -> { }));
            })
            .thenExecuteAfter(10, () -> {
                helper.assertTrue(ran.size() == 2 * EACH, "expected " + 2 * EACH
                    + " tasks to run once each, " + ran.size() + " ran");
                helper.assertTrue(notOnOwner.get() == 0, notOnOwner.get()
                    + " tasks did not run on the region that owns the target");
                assertInOrder(helper, ran, "main-");
                assertInOrder(helper, ran, "regionA-");
                unload(level, posA);
                unload(level, posB);
            })
            .thenSucceed();
    }

    private static void post(ServerLevel level, BlockPos target, ConcurrentLinkedQueue<String> ran,
                             AtomicInteger notOnOwner, String name) {
        WcpuApi.executeOnRegion(level, target, () -> {
            if (!WcpuApi.isRegionThread() || !WcpuApi.ownsCurrentRegion(level, target)) {
                notOnOwner.incrementAndGet();
            }
            ran.add(name);
        });
    }

    private static void assertInOrder(GameTestHelper helper, Iterable<String> ran, String prefix) {
        int last = -1;
        int seen = 0;
        for (String name : ran) {
            if (name.startsWith(prefix)) {
                int n = Integer.parseInt(name.substring(prefix.length()));
                helper.assertTrue(n > last, prefix + n + " ran after " + prefix + last);
                last = n;
                seen++;
            }
        }
        helper.assertTrue(seen == EACH, prefix + " tasks that ran: " + seen);
    }

    private static void load(ServerLevel level, BlockPos pos) {
        ChunkPos center = new ChunkPos(pos);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                level.setChunkForced(center.x + x, center.z + z, true);
                level.getChunk(center.x + x, center.z + z);
            }
        }
    }

    private static void unload(ServerLevel level, BlockPos pos) {
        ChunkPos center = new ChunkPos(pos);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                level.setChunkForced(center.x + x, center.z + z, false);
            }
        }
    }
}
