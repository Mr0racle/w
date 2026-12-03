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

// /wcpu region <id> isolate on|off   give the region its own task, started before the others
// /wcpu region <id> tp               teleport to the middle of the region
// The id is looked up in the level of the command source ("execute in <dim> run ...").
final class WcpuRegionCommand {

    private static final String REGION = "region";

    private WcpuRegionCommand() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal(REGION)
            .then(Commands.argument(REGION, IntegerArgumentType.integer(0))
                .then(Commands.literal("isolate")
                    .then(Commands.literal("on").executes(ctx -> isolate(ctx, true)))
                    .then(Commands.literal("off").executes(ctx -> isolate(ctx, false))))
                .then(Commands.literal("tp").executes(WcpuRegionCommand::teleport)));
    }

    private static Region region(CommandContext<CommandSourceStack> ctx) {
        LevelRegionIndex index = RegionTracker.index(ctx.getSource().getLevel());
        return index == null ? null
            : index.regionizer().regionForId(IntegerArgumentType.getInteger(ctx, REGION));
    }

    private static int isolate(CommandContext<CommandSourceStack> ctx, boolean on) {
        CommandSourceStack source = ctx.getSource();
        Region region = region(ctx);
        if (region == null) {
            return fail(source);
        }
        RegionPins.of(source.getLevel())
            .setIsolated(RegionTracker.index(source.getLevel()), region, on);
        WcpuReport.send(source, WcpuReport.text(Lang.f(on
            ? "✔ Region #%d now runs as its own task." : "✔ Region #%d shares tasks again.",
            region.id()), ChatFormatting.GREEN));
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
        int shift = RegionTracker.index(level).regionizer().sectionShift();
        long[] sections = region.sections().toLongArray();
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
        if (best == null) {
            return fail(source);
        }
        int x = best.getMiddleBlockX(), z = best.getMiddleBlockZ();
        // Under a ceiling the surface is the roof and no height is known to be free.
        if (level.dimensionType().hasCeiling() && !player.isSpectator() && !player.isCreative()) {
            WcpuReport.send(source, WcpuReport.text("✘ "
                + Lang.t("Teleporting under a ceiling needs creative or spectator mode."),
                ChatFormatting.RED));
            return 0;
        }
        double y = level.dimensionType().hasCeiling() ? player.getY()
            : level.getChunk(best.x, best.z).getHeight(Heightmap.Types.MOTION_BLOCKING, x & 15, z & 15) + 1;
        player.teleportTo(level, x + 0.5, y, z + 0.5, player.getYRot(), player.getXRot());
        return 1;
    }

    private static int fail(CommandSourceStack source) {
        WcpuReport.send(source, WcpuReport.text("✘ "
            + Lang.t("No such region here. Use the number from /wcpu regions, or stand in one."),
            ChatFormatting.RED));
        return 0;
    }
}
