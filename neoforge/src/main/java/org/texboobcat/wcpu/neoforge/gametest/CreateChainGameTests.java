package org.texboobcat.wcpu.neoforge.gametest;

import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorBlockEntity;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorPackage;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.texboobcat.wcpu.neoforge.ChainInbox;
import org.texboobcat.wcpu.region.ForeignLinks;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionTracker;

// Real Create chain conveyors, run by the GameTest server with the create-chain-conveyor rule on
// (see neoforge/build.gradle). The conveyors are far enough apart to belong to different regions,
// so every package that crosses has to go through the receiving conveyor's mailbox.
//
// Each scenario puts packages on some conveyors, runs them at speed, stops them, and counts: no
// package may be missing and none may be duplicated, and at no tick may there be more than were
// put on. Speed is set by hand; Create's kinetic network is not part of what is tested here.
@GameTestHolder("minecraft")
@PrefixGameTestTemplate(false)
public final class CreateChainGameTests {

    private static final float SPEED = 256f;
    private static final int APART = 160;
    private static final ResourceLocation CHAIN_CONVEYOR =
        ResourceLocation.fromNamespaceAndPath("create", "chain_conveyor");

    private CreateChainGameTests() {
    }

    // One conveyor in one region sends to a second one in another.
    @GameTest(template = "bastion/blocks/air", timeoutTicks = 600)
    public static void chainPackagesCrossRegionsThroughTheMailboxWithoutLoss(GameTestHelper helper) {
        scenario(helper, new int[] {0, 12}, 80);
    }

    // Both directions at once: each side's mailbox is posted to while it is also sending.
    @GameTest(template = "bastion/blocks/air", timeoutTicks = 600)
    public static void chainPackagesCrossBothWaysAtOnce(GameTestHelper helper) {
        scenario(helper, new int[] {12, 12}, 80);
    }

    // Two conveyors in two regions both send to one in a third: one mailbox, two senders.
    @GameTest(template = "bastion/blocks/air", timeoutTicks = 600)
    public static void chainPackagesFromTwoRegionsMeetInThird(GameTestHelper helper) {
        scenario(helper, new int[] {0, 12, 12}, 80);
    }

    // Plenty of packages, to catch anything that only goes wrong under load.
    @GameTest(template = "bastion/blocks/air", timeoutTicks = 900)
    public static void chainPackagesSurviveHeavyCrossRegionTraffic(GameTestHelper helper) {
        scenario(helper, new int[] {300, 300, 300}, 200);
    }

    /**
     * {@code load[i]} is how many packages conveyor i starts with, all for conveyor 0 (or for
     * conveyor 1 if i is 0). Conveyor 0 is the hub; the others are 160 blocks from it, in different
     * directions, so that all of them are in separate regions.
     */
    private static void scenario(GameTestHelper helper, int[] load, int runTicks) {
        ServerLevel level = helper.getLevel();
        LevelRegionIndex index = RegionTracker.index(level);
        helper.assertTrue(index != null, "test level has no region index");
        BlockPos hub = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockPos[] spots = new BlockPos[load.length];
        ChainConveyorBlockEntity[] ends = new ChainConveyorBlockEntity[load.length];
        int expected = java.util.Arrays.stream(load).sum();
        for (int i = 0; i < load.length; i++) {
            spots[i] = i == 0 ? hub : hub.offset(i == 1 ? APART : 0, 0, i == 1 ? 0 : APART);
        }

        helper.startSequence()
            .thenExecute(() -> {
                ForeignLinks.reset();
                for (int i = 0; i < load.length; i++) {
                    ends[i] = place(level, spots[i]);
                    helper.assertTrue(ends[i] instanceof ChainInbox,
                        "the chain conveyor mixin is not applied (is create-chain-conveyor on?)");
                    ends[i].prepareStats();
                }
                for (int i = 1; i < load.length; i++) {
                    helper.assertTrue(ends[0].addConnectionTo(spots[i])
                        && ends[i].addConnectionTo(spots[0]), "could not connect the conveyors");
                }
            })
            .thenWaitUntil(() -> {
                List<Region> regions = new ArrayList<>();
                for (BlockPos spot : spots) {
                    Region region = index.regionForChunk(new ChunkPos(spot));
                    helper.assertTrue(region != null && !regions.contains(region),
                        "the conveyors are not in separate regions yet");
                    regions.add(region);
                }
            })
            .thenExecute(() -> {
                for (int i = 0; i < load.length; i++) {
                    // Outer conveyors send to the hub; the hub sends to the first outer one.
                    BlockPos target = i == 0 ? spots[1] : spots[0];
                    for (int n = 0; n < load[i]; n++) {
                        // A position far past the end of the chain: handed on at once.
                        ChainConveyorPackage box = new ChainConveyorPackage(1000f,
                            new ItemStack(Items.STONE));
                        helper.assertTrue(ends[i].addTravellingPackage(box,
                            target.subtract(spots[i])), "package was not accepted");
                    }
                }
            })
            .thenExecuteFor(runTicks, () -> {
                for (ChainConveyorBlockEntity end : ends) {
                    end.setSpeed(SPEED);
                }
                int total = total(ends);
                helper.assertTrue(total <= expected, "a package was duplicated: " + total
                    + " packages on the conveyors, " + expected + " were put on");
            })
            .thenExecute(() -> {
                for (ChainConveyorBlockEntity end : ends) {
                    end.setSpeed(0f);
                }
            })
            .thenExecuteAfter(10, () -> {
                int total = total(ends);
                helper.assertTrue(total == expected, "packages were lost: " + total + " of "
                    + expected + " are on the conveyors");
                helper.assertTrue(ForeignLinks.top(10).stream().anyMatch(s -> s.contains(" message ")),
                    "no package went through a mailbox: " + ForeignLinks.top(10));
            })
            .thenExecute(() -> {
                for (BlockPos spot : spots) {
                    clear(level, spot);
                }
            })
            .thenSucceed();
    }

    private static ChainConveyorBlockEntity place(ServerLevel level, BlockPos pos) {
        ChunkPos center = new ChunkPos(pos);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                level.setChunkForced(center.x + x, center.z + z, true);
                level.getChunk(center.x + x, center.z + z);
            }
        }
        level.setBlock(pos, BuiltInRegistries.BLOCK.get(CHAIN_CONVEYOR).defaultBlockState(), 3);
        return level.getBlockEntity(pos) instanceof ChainConveyorBlockEntity conveyor ? conveyor : null;
    }

    private static void clear(ServerLevel level, BlockPos pos) {
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
        ChunkPos center = new ChunkPos(pos);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                level.setChunkForced(center.x + x, center.z + z, false);
            }
        }
    }

    private static int total(ChainConveyorBlockEntity[] conveyors) {
        int total = 0;
        for (ChainConveyorBlockEntity conveyor : conveyors) {
            total += conveyor.getLoopingPackages().size();
            for (var list : conveyor.getTravellingPackages().values()) {
                total += list.size();
            }
        }
        return total;
    }
}
