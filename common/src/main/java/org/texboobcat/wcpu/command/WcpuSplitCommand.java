package org.texboobcat.wcpu.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.texboobcat.wcpu.Lang;
import org.texboobcat.wcpu.SpecialRules;
import org.texboobcat.wcpu.region.CutLine;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.RegionSplitController;
import org.texboobcat.wcpu.region.RegionTracker;
import org.texboobcat.wcpu.region.SplitStats;

import java.util.List;

// /wcpu split: the region-split special rule.
//   /wcpu split         the cuts, how often the seam is crossed, and the last decision
//   /wcpu split test    check the region structure now and report every problem
//   /wcpu split off     remove every cut and stop cutting, until "on" (no restart needed)
//   /wcpu split on      allow cutting again
final class WcpuSplitCommand {

    private WcpuSplitCommand() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("split")
            .executes(ctx -> status(ctx.getSource()))
            .then(Commands.literal("test").executes(ctx -> test(ctx.getSource())))
            .then(Commands.literal("off").executes(ctx -> pause(ctx.getSource(), true)))
            .then(Commands.literal("on").executes(ctx -> pause(ctx.getSource(), false)));
    }

    private static boolean ruleOn(CommandSourceStack source) {
        if (SpecialRules.enabled(SpecialRules.REGION_SPLIT_ID)) {
            return true;
        }
        WcpuReport.send(source, WcpuReport.text(
            Lang.t("The region-split rule is off. /wcpu special enable region-split, then restart."),
            ChatFormatting.YELLOW));
        return false;
    }

    private static int status(CommandSourceStack source) {
        WcpuReport.send(source, WcpuReport.header("region split"));
        if (!ruleOn(source)) {
            return 0;
        }
        int cuts = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            RegionSplitController controller = index.split().controller();
            if (controller == null) {
                continue;
            }
            List<CutLine> lines = controller.cuts();
            cuts += lines.size();
            WcpuReport.send(source, WcpuReport.text(index.levelKey() + ": ", ChatFormatting.WHITE)
                .append(WcpuReport.text(lines.isEmpty() ? Lang.t("no cut") : lines.toString(),
                    lines.isEmpty() ? ChatFormatting.GRAY : ChatFormatting.AQUA))
                .append(WcpuReport.text(controller.paused() ? " [paused]" : "", ChatFormatting.YELLOW)));
            WcpuReport.send(source, WcpuReport.text("  " + controller.lastDecision()
                + (controller.cooldownTicksLeft() > 0
                    ? " (cooldown " + controller.cooldownTicksLeft() / 20 + " s)" : ""),
                ChatFormatting.DARK_GRAY));
        }
        WcpuReport.send(source, WcpuReport.text(String.format(
            "cuts made %d, removed %d, last %s", SplitStats.cuts(), SplitStats.uncuts(), SplitStats.lastCut()),
            ChatFormatting.GRAY));
        WcpuReport.send(source, WcpuReport.text(String.format(
            "seam crossings %d: block writes handed to the main thread %d, entity reads skipped %d, "
                + "block entities refused %d", SplitStats.crossings(), SplitStats.deferredWrites(),
            SplitStats.skippedEntityReads(), SplitStats.refusedBlockEntities()), ChatFormatting.GRAY));
        WcpuReport.send(source, WcpuReport.text(String.format("structure check failures: %d",
            SplitStats.selfCheckFailures()),
            SplitStats.selfCheckFailures() == 0 ? ChatFormatting.GRAY : ChatFormatting.RED));
        return cuts;
    }

    private static int test(CommandSourceStack source) {
        WcpuReport.send(source, WcpuReport.header("region split test"));
        int problems = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            List<String> found = index.regionizer().verifyInvariants();
            problems += found.size();
            if (found.isEmpty()) {
                WcpuReport.send(source, WcpuReport.text("✔ " + index.levelKey() + ": "
                    + index.regionizer().regionCount() + " region(s), structure is consistent"
                    + (index.regionizer().hasCuts() ? ", " + index.regionizer().cuts().size() + " cut(s)" : ""),
                    ChatFormatting.GREEN));
            }
            for (String problem : found) {
                SplitStats.selfCheckFailed();
                WcpuReport.send(source, WcpuReport.text("✘ " + index.levelKey() + ": " + problem,
                    ChatFormatting.RED));
            }
        }
        return problems == 0 ? 1 : 0;
    }

    private static int pause(CommandSourceStack source, boolean off) {
        if (!ruleOn(source)) {
            return 0;
        }
        int touched = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            RegionSplitController controller = index.split().controller();
            if (controller != null) {
                controller.setPaused(off);
                touched++;
            }
        }
        WcpuReport.send(source, WcpuReport.text(off
            ? "✔ Cuts removed and cutting stopped. /wcpu split on allows it again."
            : "✔ Cutting is allowed again.", ChatFormatting.GREEN));
        return touched;
    }
}
