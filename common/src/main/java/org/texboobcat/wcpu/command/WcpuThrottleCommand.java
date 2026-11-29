package org.texboobcat.wcpu.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.world.level.ChunkPos;
import org.texboobcat.wcpu.Lang;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionThrottle;
import org.texboobcat.wcpu.region.RegionTracker;

import java.util.concurrent.CompletableFuture;

// /wcpu throttle: slow a region down by hand, to test throttling or to hold back a known problem.
//   /wcpu throttle                      list the regions pinned by hand
//   /wcpu throttle set <id|here> <rate> pin a region to a rate (1/1, 3/4, 1/2, 1/3 ... 1/20)
//   /wcpu throttle clear <id|here|all>  give the region(s) back to the adaptive policy
// A pin lives until cleared or the server restarts, and is lost if the region is merged or split
// into a new one. The id is the region number shown by /wcpu regions, in the level you are in.
final class WcpuThrottleCommand {

    private static final String REGION = "region";
    private static final String RATE = "rate";

    private WcpuThrottleCommand() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("throttle")
            .executes(ctx -> list(ctx.getSource()))
            .then(Commands.literal("set")
                .then(Commands.literal("here").then(rate(true)))
                .then(Commands.argument(REGION, IntegerArgumentType.integer(0)).then(rate(false))))
            .then(Commands.literal("clear")
                .executes(ctx -> clear(ctx.getSource(), here(ctx.getSource())))
                .then(Commands.literal("all").executes(ctx -> clearAll(ctx.getSource())))
                .then(Commands.literal("here")
                    .executes(ctx -> clear(ctx.getSource(), here(ctx.getSource()))))
                .then(Commands.argument(REGION, IntegerArgumentType.integer(0))
                    .executes(ctx -> clear(ctx.getSource(),
                        byId(ctx.getSource(), IntegerArgumentType.getInteger(ctx, REGION))))));
    }

    private static ArgumentBuilder<CommandSourceStack, ?> rate(boolean here) {
        return Commands.argument(RATE, StringArgumentType.greedyString())
            .suggests(WcpuThrottleCommand::suggestRates)
            .executes(ctx -> set(ctx, here));
    }

    private static CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> suggestRates(
        CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder) {
        return SharedSuggestionProvider.suggest(RegionThrottle.rungLabels(), builder);
    }

    private static int set(CommandContext<CommandSourceStack> ctx, boolean here) {
        CommandSourceStack source = ctx.getSource();
        String label = StringArgumentType.getString(ctx, RATE).trim();
        int rung = RegionThrottle.parseRung(label);
        if (rung < 0) {
            return fail(source, Lang.f("Unknown rate '%s'. Use one of: %s", label,
                String.join(", ", RegionThrottle.rungLabels())));
        }
        Region region = here ? here(source) : byId(source, IntegerArgumentType.getInteger(ctx, REGION));
        if (region == null) {
            return fail(source, Lang.t("No such region here. Use the number from /wcpu regions, or stand in one."));
        }
        // "1/1" is full speed, which is the same as clearing the pin but kept explicit.
        pin(region, rung == 0 ? -1 : rung);
        say(source, Lang.f("✔ Region #%d is now held at %s (%.1f TPS) until cleared.", region.id(),
            label, 20.0 * shareOf(label)), ChatFormatting.GREEN);
        return 1;
    }

    // 3/4 -> 0.75, 1/20 -> 0.05: the share of normal speed a label stands for.
    private static double shareOf(String label) {
        String[] parts = label.split("/");
        return Double.parseDouble(parts[0]) / Double.parseDouble(parts[1]);
    }

    // Removing a pin starts the region from full speed again, rather than leaving it to climb back
    // rung by rung (the adaptive policy then slows it again at once if it needs to).
    private static void pin(Region region, int rung) {
        region.setForcedRung(rung);
        if (rung < 0) {
            region.setTickDivisor(1);
            region.setRelax(-1, 0);
        }
    }

    private static int clear(CommandSourceStack source, Region region) {
        if (region == null) {
            return fail(source, Lang.t("No such region here. Use the number from /wcpu regions, or stand in one."));
        }
        pin(region, -1);
        say(source, Lang.f("✔ Region #%d is back under the adaptive policy.", region.id()), ChatFormatting.GREEN);
        return 1;
    }

    private static int clearAll(CommandSourceStack source) {
        int cleared = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            for (Region region : index.regionizer().regions()) {
                if (region.forcedRung() >= 0) {
                    pin(region, -1);
                    cleared++;
                }
            }
        }
        say(source, Lang.f("✔ Released %d pinned region(s).", cleared), ChatFormatting.GREEN);
        return cleared;
    }

    private static int list(CommandSourceStack source) {
        WcpuReport.send(source, WcpuReport.header("throttle"));
        int pinned = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            for (Region region : index.regionizer().regions()) {
                if (region.forcedRung() >= 0) {
                    pinned++;
                    say(source, Lang.f("#%d  %s  %s (%.1f TPS)", region.id(), index.levelKey(),
                        region.rateLabel(), region.rateTps()), ChatFormatting.YELLOW);
                }
            }
        }
        if (pinned == 0) {
            say(source, Lang.t("No regions are pinned by hand."), ChatFormatting.GRAY);
        }
        say(source, Lang.t("/wcpu throttle set <id|here> <rate>  |  /wcpu throttle clear <id|here|all>"),
            ChatFormatting.DARK_GRAY);
        return pinned;
    }

    private static Region byId(CommandSourceStack source, int id) {
        LevelRegionIndex index = RegionTracker.index(source.getLevel());
        return index == null ? null : index.regionizer().regionForId(id);
    }

    private static Region here(CommandSourceStack source) {
        LevelRegionIndex index = RegionTracker.index(source.getLevel());
        if (index == null) {
            return null;
        }
        ChunkPos chunk = new ChunkPos(net.minecraft.core.BlockPos.containing(source.getPosition()));
        return index.regionizer().regionForChunk(chunk.x, chunk.z);
    }

    private static int fail(CommandSourceStack source, String message) {
        say(source, "✘ " + message, ChatFormatting.RED);
        return 0;
    }

    private static void say(CommandSourceStack source, String message, ChatFormatting color) {
        WcpuReport.send(source, WcpuReport.text(message, color));
    }
}
