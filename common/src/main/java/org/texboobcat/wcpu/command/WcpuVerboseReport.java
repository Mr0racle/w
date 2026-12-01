package org.texboobcat.wcpu.command;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import org.texboobcat.wcpu.Config;
import org.texboobcat.wcpu.Lang;
import org.texboobcat.wcpu.guard.ViolationLog;
import org.texboobcat.wcpu.region.DeferredMainThreadWork;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionSectionPos;
import org.texboobcat.wcpu.region.RegionShardedEntityStorage;
import org.texboobcat.wcpu.region.RegionTracker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

// The detailed views (/wcpu regions verbose, /wcpu violations) in the same colored style as
// /wcpu status and /wcpu regions. The plain-text versions stay available as "raw".
final class WcpuVerboseReport {

    private static final int MAX_VIOLATION_SITES = 10;
    private static final String INDENT = "  ";

    private WcpuVerboseReport() {
    }

    private static MutableComponent text(String value, ChatFormatting... formats) {
        return WcpuReport.text(value, formats);
    }

    private static void send(CommandSourceStack source, MutableComponent line) {
        WcpuReport.send(source, line);
    }

    private static MutableComponent indented(MutableComponent line) {
        return text(INDENT).append(line);
    }

    private static MutableComponent number(long value) {
        return text(String.valueOf(value), ChatFormatting.WHITE);
    }

    private static MutableComponent warnIfPositive(String format, long value) {
        return text(Lang.f(format, value), value > 0 ? ChatFormatting.YELLOW : ChatFormatting.GRAY);
    }

    // ---- regions verbose ---------------------------------------------------------------------

    static int regions(CommandSourceStack source) {
        send(source, WcpuReport.header("regions (detailed)"));
        if (!Config.regionsEnabled) {
            send(source, text(Lang.t("✘ Region tracking is disabled"), ChatFormatting.RED));
            return 0;
        }
        sendGlobal(source);
        int total = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            total += sendIndex(source, index);
        }
        send(source, WcpuReport.label("Total", text(Lang.f("%d region(s)", total), ChatFormatting.WHITE)));
        return total;
    }

    private static void sendGlobal(CommandSourceStack source) {
        String mode = WcpuCommand.executionMode();
        ChatFormatting color = mode.contains("DEGRADED") ? ChatFormatting.RED
            : mode.startsWith("serial") ? ChatFormatting.YELLOW : ChatFormatting.GREEN;
        send(source, WcpuReport.label("Execution", text(mode, color)));

        MutableComponent storage = WcpuReport.label("Entity storage", WcpuReport.flag(Config.shardEntityStorage));
        if (Config.shardEntityStorage) {
            storage.append(WcpuReport.sep()).append(text(Lang.f("%d storage(s), %d shard(s)",
                RegionShardedEntityStorage.liveInstances(), RegionShardedEntityStorage.totalShards()),
                ChatFormatting.WHITE));
        }
        send(source, storage);

        long callbacksDeferred = 0;
        long callbacksReplayed = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            callbacksDeferred += index.deferredCallbacks().deferredCount();
            callbacksReplayed += index.deferredCallbacks().replayedCount();
        }
        // Shown because deferral silently stopping looks exactly like deferral working.
        send(source, WcpuReport.label("Deferred to main thread", text(Lang.f("%d/%d entity callback(s)",
                callbacksReplayed, callbacksDeferred), ChatFormatting.WHITE))
            .append(WcpuReport.sep()).append(text(Lang.f("%d/%d level write(s)",
                DeferredMainThreadWork.replayedCount(), DeferredMainThreadWork.deferredCount()),
                ChatFormatting.WHITE))
            .append(WcpuReport.sep()).append(warnIfPositive("%d autosave(s) postponed",
                RegionTracker.deferredAutosaves())));
    }

    private static int sendIndex(CommandSourceStack source, LevelRegionIndex index) {
        List<Region> regions = new ArrayList<>(index.regionizer().regions());
        regions.sort(Comparator.comparingDouble(WcpuReport::costMs).reversed());
        send(source, text(index.levelKey(), ChatFormatting.AQUA)
            .append(text(Lang.f(" - %d region(s), %d ticking chunk(s)",
                index.regionizer().regionCount(), index.tickingChunkCount()), ChatFormatting.GRAY)));
        sendIndexStats(source, index);
        for (Region region : regions) {
            send(source, WcpuReport.regionRow(source, index, region));
            send(source, regionDetails(index, region));
        }
        return regions.size();
    }

    private static void sendIndexStats(CommandSourceStack source, LevelRegionIndex index) {
        int shift = index.regionizer().sectionShift();
        send(source, indented(WcpuReport.label("Grid", text(Lang.f("%dx%d chunks", 1 << shift, 1 << shift),
                ChatFormatting.WHITE))
            .append(WcpuReport.sep()).append(WcpuReport.label("merge radius",
                number(index.regionizer().mergeRadius())))
            .append(WcpuReport.sep()).append(WcpuReport.label("merges", number(index.regionizer().mergeCount())))
            .append(WcpuReport.sep()).append(WcpuReport.label("splits", number(index.regionizer().splitCount())))));
        send(source, indented(WcpuReport.label("Region map", text(Lang.f("update %.3f ms, verify %.3f ms (peak %.3f)",
                index.lastUpdateNanos() / 1_000_000.0, index.lastVerifyNanos() / 1_000_000.0,
                index.peakVerifyNanos() / 1_000_000.0), ChatFormatting.WHITE))
            .append(WcpuReport.sep()).append(text(Lang.f("%d drift", index.discrepancies()),
                index.discrepancies() == 0 ? ChatFormatting.GREEN : ChatFormatting.RED))));
        send(source, indented(WcpuReport.label("Ownership snapshot", text(Lang.f(
                "last %.3f ms (peak %.3f), %d section(s), %d publication(s), %d failure(s)",
                index.ownershipSnapshotLastBuildNanos() / 1_000_000.0,
                index.ownershipSnapshotPeakBuildNanos() / 1_000_000.0,
                index.ownershipSnapshotSectionCount(), index.ownershipSnapshotPublications(),
                index.ownershipSnapshotFailures()), ChatFormatting.WHITE))));
        send(source, indented(WcpuReport.label("Entities", WcpuReport.flag(Config.scopedEntityTicking))
            .append(WcpuReport.sep()).append(text(WcpuReport.ms(index.lastEntityTickNanos()), ChatFormatting.WHITE))
            .append(WcpuReport.sep()).append(warnIfPositive("%d orphan(s)", index.orphanEntityCount()))
            .append(WcpuReport.sep()).append(warnIfPositive("%d misplaced (repaired)", index.entityDiscrepancies()))));
        send(source, indented(WcpuReport.label("Block entities", WcpuReport.flag(Config.scopedBlockEntityTicking))
            .append(WcpuReport.sep()).append(text(Lang.f("%s grouping",
                WcpuReport.ms(index.lastBlockEntityGroupNanos())), ChatFormatting.WHITE))
            .append(WcpuReport.sep()).append(warnIfPositive("%d orphan(s)", index.orphanBlockEntityCount()))));
        send(source, indented(WcpuReport.label("Throttle", WcpuReport.flag(Config.adaptiveThrottling))
            .append(WcpuReport.sep()).append(text(Lang.f("budget floor %.1f ms", Config.regionBudgetMillis),
                ChatFormatting.WHITE))
            .append(WcpuReport.sep()).append(warnIfPositive("%d region(s) throttled", index.lastThrottledRegions()))));
        send(source, indented(WcpuReport.label("Parallel", text(Lang.f("%d region(s) dispatched",
                index.lastParallelRegions()), ChatFormatting.WHITE))
            .append(WcpuReport.sep()).append(warnIfPositive("%d still busy (skipped)", index.lastSkippedRegions()))
            .append(WcpuReport.sep()).append(warnIfPositive("%d unavailable-chunk miss(es)",
                RegionTracker.unavailableChunks()))));
    }

    private static MutableComponent regionDetails(LevelRegionIndex index, Region region) {
        long anySection = region.sections().iterator().nextLong();
        int shift = index.regionizer().sectionShift();
        int blockX = RegionSectionPos.x(anySection) << (shift + 4);
        int blockZ = RegionSectionPos.z(anySection) << (shift + 4);
        MutableComponent rate = text(Lang.f("rate %s (%.1f TPS)", region.rateLabel(), region.rateTps()),
            region.throttled() ? ChatFormatting.YELLOW : ChatFormatting.GREEN);
        return text("    ", ChatFormatting.DARK_GRAY)
            .append(text(Lang.f("%d section(s)", region.sectionCount()), ChatFormatting.GRAY))
            .append(WcpuReport.sep())
            .append(text(Lang.f("entities %s", WcpuReport.ms(region.lastTickNanos())), ChatFormatting.GRAY))
            .append(WcpuReport.sep())
            .append(text(Lang.f("block entities %s", WcpuReport.ms(region.lastBlockEntityNanos())),
                ChatFormatting.GRAY))
            .append(WcpuReport.sep()).append(rate)
            .append(WcpuReport.sep())
            .append(text(Lang.f("near [%d, %d]", blockX, blockZ), ChatFormatting.GRAY))
            .append(WcpuReport.sep())
            .append(text(Lang.f("last thread %s", region.lastThreadName()), ChatFormatting.DARK_GRAY));
    }

    // ---- violations --------------------------------------------------------------------------

    static int violations(CommandSourceStack source) {
        ViolationLog log = RegionTracker.violations();
        long total = log.total();
        send(source, WcpuReport.header("violations"));
        if (total == 0) {
            send(source, text(Lang.t("✔ No ownership violations recorded"), ChatFormatting.GREEN));
            return 0;
        }
        send(source, text(Lang.f("✘ %d violation(s) across %d distinct site(s)", total, log.distinctSites()),
            ChatFormatting.RED));
        String currentLevel = source.getLevel().dimension().location().toString();
        int shown = 0;
        for (ViolationLog.Entry entry : log.entries()) {
            if (shown++ >= MAX_VIOLATION_SITES) {
                send(source, text(Lang.f("  ... %d more site(s)", log.distinctSites() - MAX_VIOLATION_SITES),
                    ChatFormatting.DARK_GRAY));
                break;
            }
            send(source, violationRow(entry, currentLevel));
        }
        send(source, text(Lang.t("Clear the log: /wcpu violations clear"), ChatFormatting.DARK_GRAY));
        return (int) Math.min(total, Integer.MAX_VALUE);
    }

    private static MutableComponent violationRow(ViolationLog.Entry entry, String currentLevel) {
        int blockX = entry.chunkX() << 4;
        int blockZ = entry.chunkZ() << 4;
        MutableComponent row = text("x" + entry.count() + " ", ChatFormatting.RED)
            .append(text("#" + entry.regionId() + " ", ChatFormatting.WHITE))
            .append(text(entry.mode() + " ", ChatFormatting.GOLD))
            .append(text(entry.levelKey() + " ", ChatFormatting.AQUA))
            .append(text(Lang.f("[%d, %d]", blockX, blockZ), ChatFormatting.GRAY))
            .append(WcpuReport.sep())
            .append(text(entry.site(), ChatFormatting.DARK_GRAY));
        boolean sameLevel = currentLevel.equals(entry.levelKey());
        return row.withStyle(style -> {
            style = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                text(entry.site(), ChatFormatting.GRAY)));
            return sameLevel
                ? style.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,
                    "/tp @s " + blockX + " ~ " + blockZ))
                : style;
        });
    }

    static int violationsCleared(CommandSourceStack source) {
        RegionTracker.violations().clear();
        org.texboobcat.wcpu.region.ForeignAccessStats.reset();
        send(source, text(Lang.t("✔ Violation log cleared"), ChatFormatting.GREEN));
        return 1;
    }
}
