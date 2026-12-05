package org.texboobcat.wcpu.neoforge.gametest;

import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorBlockEntity;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorPackage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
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
// (see neoforge/build.gradle). The two conveyors are far enough apart to belong to different
// regions, so every package that crosses has to go through the receiving conveyor's mailbox.
@GameTestHolder("minecraft")
@PrefixGameTestTemplate(false)
public final class CreateChainGameTests {

    private static final int PACKAGES = 12;
    private static final float SPEED = 256f;
    private static final int APART = 160;
    private static final ResourceLocation CHAIN_CONVEYOR =
        ResourceLocation.fromNamespaceAndPath("create", "chain_conveyor");

    private CreateChainGameTests() {
    }

    @GameTest(template = "bastion/blocks/air", timeoutTicks = 600)
    public static void chainPackagesCrossRegionsThroughTheMailboxWithoutLoss(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        LevelRegionIndex index = RegionTracker.index(level);
        helper.assertTrue(index != null, "test level has no region index");
        BlockPos aPos = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockPos bPos = aPos.offset(APART, 0, 0);
        ChainConveyorBlockEntity[] ends = new ChainConveyorBlockEntity[2];

        helper.startSequence()
            .thenExecute(() -> {
                ForeignLinks.reset();
                ends[0] = place(level, aPos);
                ends[1] = place(level, bPos);
                helper.assertTrue(ends[0] != null && ends[1] != null,
                    "chain conveyor block entity was not created");
                helper.assertTrue(ends[0] instanceof ChainInbox && ends[1] instanceof ChainInbox,
                    "the chain conveyor mixin is not applied (is create-chain-conveyor on?)");
                // Create prepares this on a conveyor's first tick, which has not happened yet.
                ends[0].prepareStats();
                ends[1].prepareStats();
                helper.assertTrue(ends[0].addConnectionTo(bPos) && ends[1].addConnectionTo(aPos),
                    "could not connect the two chain conveyors");
            })
            .thenWaitUntil(() -> {
                Region a = index.regionForChunk(new ChunkPos(aPos));
                Region b = index.regionForChunk(new ChunkPos(bPos));
                helper.assertTrue(a != null && b != null && a != b,
                    "the two conveyors are not in two separate regions yet");
            })
            .thenExecute(() -> {
                BlockPos toB = bPos.subtract(aPos);
                for (int i = 0; i < PACKAGES; i++) {
                    // A position far past the end of the chain: the conveyor hands it on at once.
                    ChainConveyorPackage box = new ChainConveyorPackage(1000f, new ItemStack(Items.STONE));
                    helper.assertTrue(ends[0].addTravellingPackage(box, toB),
                        "package was not accepted by the first conveyor");
                }
            })
            .thenExecuteFor(80, () -> {
                ends[0].setSpeed(SPEED);
                ends[1].setSpeed(SPEED);
                int total = count(ends[0]) + count(ends[1]);
                helper.assertTrue(total <= PACKAGES, "a package was duplicated: " + total
                    + " packages on the two conveyors, " + PACKAGES + " were put on");
            })
            .thenExecute(() -> {
                ends[0].setSpeed(0f);
                ends[1].setSpeed(0f);
            })
            .thenExecuteAfter(10, () -> {
                int total = count(ends[0]) + count(ends[1]);
                helper.assertTrue(total == PACKAGES, "packages were lost: " + total + " of "
                    + PACKAGES + " are on the two conveyors");
                helper.assertTrue(ForeignLinks.top(10).stream().anyMatch(s -> s.contains(" message ")),
                    "no package went through a mailbox (is create-chain-conveyor on?): "
                        + ForeignLinks.top(10));
            })
            .thenExecute(() -> {
                clear(level, aPos);
                clear(level, bPos);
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

    private static int count(ChainConveyorBlockEntity conveyor) {
        int total = conveyor.getLoopingPackages().size();
        for (var list : conveyor.getTravellingPackages().values()) {
            total += list.size();
        }
        return total;
    }
}
