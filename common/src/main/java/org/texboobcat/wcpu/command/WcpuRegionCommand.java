package org.texboobcat.wcpu.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;
import org.texboobcat.wcpu.Lang;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionPins;
import org.texboobcat.wcpu.region.RegionSectionPos;
import org.texboobcat.wcpu.region.RegionTracker;
import org.texboobcat.wcpu.region.RegionWorkers;

// /wcpu region <id> worker <n|auto>  run the region only on that worker thread, in its own task
// /wcpu region <id> tp               teleport to the middle of the region
// The id is looked up in the level of the command source ("execute in <dim> run ...").
final class WcpuRegionCommand {

    private static final String REGION = "region";
    private static final String WORKER = "worker";

    private WcpuRegionCommand() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal(REGION)
            .then(Commands.argument(REGION, IntegerArgumentType.integer(0))
                .then(Commands.literal(WORKER)
                    .then(Commands.literal("auto").executes(ctx -> worker(ctx, -1)))
                    .then(Commands.argument(WORKER, IntegerArgumentType.integer(0))
                        .executes(ctx -> worker(ctx, IntegerArgumentType.getInteger(ctx, WORKER)))))
                .then(Commands.literal("tp").executes(WcpuRegionCommand::teleport)));
    }

    private static Region region(CommandContext<CommandSourceStack> ctx) {
        LevelRegionIndex index = RegionTracker.index(ctx.getSource().getLevel());
        return index == null ? null
            : index.regionizer().regionForId(IntegerArgumentType.getInteger(ctx, REGION));
    }

    private static int worker(CommandContext<CommandSourceStack> ctx, int worker) {
        CommandSourceStack source = ctx.getSource();
        Region region = region(ctx);
        if (region == null) {
            return fail(source);
        }
        if (worker >= RegionWorkers.poolSize()) {
            WcpuReport.send(source, WcpuReport.text("✘ " + Lang.f("There are only %d workers (0-%d).",
                RegionWorkers.poolSize(), RegionWorkers.poolSize() - 1), ChatFormatting.RED));
            return 0;
        }
        RegionPins.of(source.getLevel())
            .setWorker(RegionTracker.index(source.getLevel()), region, worker);
        WcpuReport.send(source, WcpuReport.text(worker < 0
            ? Lang.f("✔ Region #%d runs on any worker again.", region.id())
            : Lang.f("✔ Region #%d now runs only on worker T%d.", region.id(), worker),
            ChatFormatting.GREEN));
        return 1;
    }

    private static int teleport(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        Region region = region(ctx);
        if (region == null) {
            return fail(source);
        }
        ServerLevel level = source.getLevel();
        ChunkPos target = nearestLoadedChunk(level, region);
        if (target == null) {
            return fail(source);
        }
        if (needsCreativeUnderCeiling(level, player)) {
            return rejectCeilingTeleport(source);
        }
        teleportToChunk(level, player, target);
        return 1;
    }

    private static ChunkPos nearestLoadedChunk(ServerLevel level, Region region) {
        int shift = RegionTracker.index(level).regionizer().sectionShift();
        long[] sections = region.sections().toLongArray();
        if (sections.length == 0) {
            return null;
        }
        double meanX = 0, meanZ = 0;
        for (long section : sections) {
            meanX += (double) RegionSectionPos.x(section) / sections.length;
            meanZ += (double) RegionSectionPos.z(section) / sections.length;
        }
        // The loaded chunk nearest to the middle, so the destination never has to be generated.
        ChunkPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (long section : sections) {
            ChunkPos chunk = new ChunkPos((RegionSectionPos.x(section) << shift) + (1 << shift) / 2,
                (RegionSectionPos.z(section) << shift) + (1 << shift) / 2);
            double distance = Math.hypot(RegionSectionPos.x(section) - meanX,
                RegionSectionPos.z(section) - meanZ);
            if (distance < bestDistance && level.getChunkSource().getChunkNow(chunk.x, chunk.z) != null) {
                best = chunk;
                bestDistance = distance;
            }
        }
        return best;
    }

    private static boolean needsCreativeUnderCeiling(ServerLevel level, ServerPlayer player) {
        return level.dimensionType().hasCeiling() && !player.isSpectator() && !player.isCreative();
    }

    private static int rejectCeilingTeleport(CommandSourceStack source) {
        WcpuReport.send(source, WcpuReport.text("✘ "
            + Lang.t("Teleporting under a ceiling needs creative or spectator mode."),
            ChatFormatting.RED));
        return 0;
    }

    private static void teleportToChunk(ServerLevel level, ServerPlayer player, ChunkPos target) {
        int x = target.getMiddleBlockX(), z = target.getMiddleBlockZ();
        // Under a ceiling the surface is the roof and no height is known to be free.
        double y = level.dimensionType().hasCeiling() ? player.getY()
            : level.getChunk(target.x, target.z).getHeight(Heightmap.Types.MOTION_BLOCKING, x & 15, z & 15) + 1;
        player.teleportTo(level, x + 0.5, y, z + 0.5, player.getYRot(), player.getXRot());
    }

    private static int fail(CommandSourceStack source) {
        WcpuReport.send(source, WcpuReport.text("✘ "
            + Lang.t("No such region here. Use the number from /wcpu regions, or stand in one."),
            ChatFormatting.RED));
        return 0;
    }
}
