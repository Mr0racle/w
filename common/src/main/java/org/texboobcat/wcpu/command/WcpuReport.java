package org.texboobcat.wcpu.command;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import org.texboobcat.wcpu.Config;
import org.texboobcat.wcpu.Lang;
import org.texboobcat.wcpu.SablePlots;
import org.texboobcat.wcpu.region.ForeignAccessStats;
import org.texboobcat.wcpu.region.ForeignLinks;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.LoadBalancePlanner;
import org.texboobcat.wcpu.region.MainThreadBoundaries;
import org.texboobcat.wcpu.region.PhaseStats;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionLoad;
import org.texboobcat.wcpu.region.RegionSectionPos;
import org.texboobcat.wcpu.region.RegionTracker;
import org.texboobcat.wcpu.region.RegionWorkers;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

// Readable output for the wcpu commands: a verdict first, then colored rows with load bars,
// in the spirit of spark and /neoforge tps. Thresholds are against the 50 ms tick budget.
final class WcpuReport {

    private static final double BUDGET_MS = 50.0;
    private static final double WARN_MS = 10.0;
    private static final double BAD_MS = 25.0;
    // One region this heavy and this large a share of all region time leaves little to parallelise.
    private static final double DOMINANT_MS = 5.0;
    private static final double DOMINANT_SHARE = 0.6;
    private static final int BAR = 12;
    private static final int DEFAULT_ROWS = 10;
    private static final String SEP = " | ";

    private WcpuReport() {
    }

    // ---- building blocks ---------------------------------------------------------------------

    static MutableComponent text(String value, ChatFormatting... formats) {
        return Component.literal(value).withStyle(formats);
    }

    static ChatFormatting level(double ms) {
        if (ms >= BAD_MS) {
            return ChatFormatting.RED;
        }
        return ms >= WARN_MS ? ChatFormatting.YELLOW : ChatFormatting.GREEN;
    }

    static MutableComponent bar(double ms) {
        int filled = (int) Math.max(0, Math.min(BAR, Math.round(ms / BUDGET_MS * BAR)));
        return text("█".repeat(filled), level(ms)).append(text("░".repeat(BAR - filled), ChatFormatting.DARK_GRAY));
    }

    static MutableComponent header(String title) {
        return text("wcpu ", ChatFormatting.GOLD, ChatFormatting.BOLD)
            .append(text("» ", ChatFormatting.DARK_GRAY))
            .append(text(Lang.t(title), ChatFormatting.GRAY));
    }

    static MutableComponent label(String name, MutableComponent value) {
        return text(Lang.t(name) + " ", ChatFormatting.DARK_AQUA).append(value);
    }

    static MutableComponent sep() {
        return text(SEP, ChatFormatting.DARK_GRAY);
    }

    static String ms(double nanos) {
        return String.format("%.1f ms", nanos / 1_000_000.0);
    }

    static void send(CommandSourceStack source, MutableComponent line) {
        source.sendSuccess(() -> line, false);
    }

    static double costMs(Region region) {
        RegionLoad load = region.load();
        long nanos = load.samples() > 0 ? load.cost() : region.lastTickNanos() + region.lastBlockEntityNanos();
        return nanos / 1_000_000.0;
    }

    static String dominant(RegionLoad load) {
        double entities = load.average(RegionLoad.Metric.ENTITY);
        double blockEntities = load.average(RegionLoad.Metric.BLOCK_ENTITY);
        double scheduled = load.average(RegionLoad.Metric.SCHEDULED);
        double sum = entities + blockEntities + scheduled;
        if (sum <= 0.0) {
            return Lang.t("no data yet");
        }
        String name = Lang.t("entities");
        double top = entities;
        if (blockEntities > top) {
            name = Lang.t("block entities");
            top = blockEntities;
        }
        if (scheduled > top) {
            name = Lang.t("scheduled ticks");
            top = scheduled;
        }
        return name + " " + Math.round(100.0 * top / sum) + "%";
    }

    private static List<Region> allRegions() {
        List<Region> regions = new ArrayList<>();
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            regions.addAll(index.regionizer().regions());
        }
        regions.sort(Comparator.comparingDouble(WcpuReport::costMs).reversed());
        return regions;
    }

    private static long phaseFailures() {
        long failures = 0;
        for (PhaseStats.Snapshot phase : PhaseStats.snapshots()) {
            failures += phase.failures();
        }
        return failures;
    }

    // ---- status ------------------------------------------------------------------------------

    static int status(CommandSourceStack source) {
        send(source, header("status"));
        send(source, verdict());
        String mode = Lang.t(!Config.parallelTicking ? "serial"
            : Config.asyncRegionLoops ? "async" : "staged (barrier)");
        send(source, label("Mode", text(mode, ChatFormatting.WHITE))
            .append(sep()).append(label("workers", text(String.valueOf(RegionWorkers.poolSize()), ChatFormatting.WHITE)))
            .append(sep()).append(label("balancing", flag(RegionWorkers.balancing()))));
        int regions = 0;
        int chunks = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            regions += index.regionizer().regionCount();
            chunks += index.tickingChunkCount();
        }
        send(source, label("Regions", text(String.valueOf(regions), ChatFormatting.WHITE))
            .append(sep()).append(label("ticking chunks", text(String.valueOf(chunks), ChatFormatting.WHITE)))
            .append(sep()).append(label("server tick", text(ms(RegionTracker.serverTickNanos()),
                level(RegionTracker.serverTickNanos() / 1_000_000.0)))));
        long violations = RegionTracker.violations().total();
        long failures = phaseFailures();
        send(source, label("Safety", text(Lang.f("%d violation(s)", violations),
                violations == 0 ? ChatFormatting.GREEN : ChatFormatting.RED))
            .append(sep()).append(text(Lang.f("%d failure(s)", failures),
                failures == 0 ? ChatFormatting.GREEN : ChatFormatting.RED)));
        sendDominanceLine(source);
        long refused = RegionTracker.foreignBlockEntityRefusals();
        if (refused > 0) {
            send(source, text(Lang.f("%d access(es) across running regions refused (safe)",
                refused), ChatFormatting.YELLOW));
            send(source, text("  " + String.join(", ", ForeignAccessStats.top(4)), ChatFormatting.GRAY));
            send(source, text("  links: " + String.join("; ", ForeignLinks.top(3)), ChatFormatting.GRAY));
        }
        sendSableLine(source);
        sendSpecialRulesLine(source);
        return regions;
    }

    private static void sendSpecialRulesLine(CommandSourceStack source) {
        List<String> active = org.texboobcat.wcpu.SpecialRules.activeIds();
        if (!active.isEmpty()) {
            send(source, label("Special rules", text(String.join(", ", active), ChatFormatting.GOLD)));
        }
    }

    // A single region carrying most of the work cannot be spread over workers; say so, and say
    // what to try, instead of leaving the server owner to work it out from the region list.
    private static void sendDominanceLine(CommandSourceStack source) {
        List<Region> regions = allRegions();
        if (regions.isEmpty() || RegionWorkers.poolSize() < 2) {
            return;
        }
        double total = 0.0;
        for (Region region : regions) {
            total += costMs(region);
        }
        Region worst = regions.get(0);
        double ms = costMs(worst);
        double share = total > 0.0 ? ms / total : 0.0;
        if (ms < DOMINANT_MS || share < DOMINANT_SHARE) {
            return;
        }
        send(source, text(Lang.f("! Region #%d is %d%% of all region time (%.1f ms, up to %d chunks): "
                + "workers cannot split it. Try a lower regions.mergeRadius",
            worst.id(), Math.round(100.0 * share), ms, worst.chunkSpan()), ChatFormatting.YELLOW));
    }

    // Only when Sable is installed: whether workers can read its plot chunks, and why not.
    private static void sendSableLine(CommandSourceStack source) {
        String sable = SablePlots.status();
        if (sable != null) {
            boolean active = "active".equals(sable);
            send(source, label("Sable plots", text(Lang.t(sable),
                active ? ChatFormatting.GREEN : ChatFormatting.RED)));
        }
    }

    static MutableComponent flag(boolean on) {
        return on ? text(Lang.t("ON"), ChatFormatting.GREEN) : text(Lang.t("OFF"), ChatFormatting.RED);
    }

    private static MutableComponent verdict() {
        if (!Config.regionsEnabled) {
            return text(Lang.t("✘ Region tracking is disabled"), ChatFormatting.RED);
        }
        if (!RegionTracker.parallelAllowed()) {
            if (RegionTracker.pausedTemporarily()) {
                return text(Lang.f("! Parallel ticking paused, %.1f s left: ",
                    RegionTracker.pauseSecondsLeft()) + RegionTracker.degradeReason(),
                    ChatFormatting.YELLOW);
            }
            return text(Lang.t("✘ DEGRADED to serial: ") + RegionTracker.degradeReason(), ChatFormatting.RED);
        }
        if (!RegionWorkers.isRunning()) {
            return text(Lang.t("! Region workers are not running"), ChatFormatting.YELLOW);
        }
        if (RegionTracker.violations().total() > 0) {
            return text(Lang.f("✘ %d ownership violation(s): /wcpu violations",
                RegionTracker.violations().total()), ChatFormatting.RED);
        }
        List<Region> regions = allRegions();
        if (regions.isEmpty()) {
            return text(Lang.t("No active regions"), ChatFormatting.GRAY);
        }
        Region worst = regions.get(0);
        double ms = costMs(worst);
        String detail = Lang.f("region #%d: %.1f ms (%s)", worst.id(), ms, dominant(worst.load()));
        if (ms >= BAD_MS) {
            return text(Lang.t("✘ Bottleneck: ") + detail, ChatFormatting.RED);
        }
        if (ms >= WARN_MS) {
            return text(Lang.t("! Heaviest ") + detail, ChatFormatting.YELLOW);
        }
        return text(Lang.t("✔ Healthy. Heaviest ") + detail, ChatFormatting.GREEN);
    }

    // ---- regions -----------------------------------------------------------------------------

    static int regions(CommandSourceStack source, boolean all) {
        send(source, header("regions"));
        int total = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            List<Region> regions = new ArrayList<>(index.regionizer().regions());
            regions.sort(Comparator.comparingDouble(WcpuReport::costMs).reversed());
            send(source, text(index.levelKey(), ChatFormatting.AQUA)
                .append(text(Lang.f(" - %d region(s), %d ticking chunk(s), merges %d, splits %d",
                    regions.size(), index.tickingChunkCount(), index.regionizer().mergeCount(),
                    index.regionizer().splitCount()), ChatFormatting.GRAY)));
            int shown = 0;
            for (Region region : regions) {
                if (!all && shown++ >= DEFAULT_ROWS) {
                    send(source, text(Lang.f("  ... %d more (/wcpu regions all)",
                        regions.size() - DEFAULT_ROWS), ChatFormatting.DARK_GRAY));
                    break;
                }
                send(source, regionRow(source, index, region));
            }
            total += regions.size();
        }
        if (total == 0) {
            send(source, text(Lang.t("No active regions"), ChatFormatting.GRAY));
        }
        return total;
    }

    static MutableComponent regionRow(CommandSourceStack source, LevelRegionIndex index, Region region) {
        RegionLoad load = region.load();
        double ms = costMs(region);
        long anySection = region.sections().iterator().nextLong();
        int shift = index.regionizer().sectionShift();
        int blockX = RegionSectionPos.x(anySection) << (shift + 4);
        int blockZ = RegionSectionPos.z(anySection) << (shift + 4);

        MutableComponent hover = text(Lang.f("Region #%d\n", region.id()), ChatFormatting.GOLD)
            .append(text(Lang.f("entities %s\n", ms(load.average(RegionLoad.Metric.ENTITY))), ChatFormatting.GRAY))
            .append(text(Lang.f("block entities %s\n", ms(load.average(RegionLoad.Metric.BLOCK_ENTITY))), ChatFormatting.GRAY))
            .append(text(Lang.f("scheduled %s\n", ms(load.average(RegionLoad.Metric.SCHEDULED))), ChatFormatting.GRAY))
            .append(text(Lang.f("queue %d msg\n", Math.round(load.average(RegionLoad.Metric.QUEUE))), ChatFormatting.GRAY))
            .append(text(Lang.f("CPU %d%% of a tick\n", Math.round(100.0 * load.average(RegionLoad.Metric.CPU))), ChatFormatting.GRAY))
            .append(text(Lang.f("%d section(s), up to %d chunk(s), near [%d, %d]\n",
                region.sectionCount(), region.chunkSpan(), blockX, blockZ), ChatFormatting.GRAY))
            .append(text(Lang.f("last thread %s", region.lastThreadName()), ChatFormatting.GRAY));
        MutableComponent row = text("#" + region.id() + " ", ChatFormatting.WHITE)
            .append(bar(ms))
            .append(text(" " + String.format("%.1f ms", ms), level(ms)))
            .append(text(" " + dominant(load), ChatFormatting.GRAY))
            .append(sep())
            .append(text(Lang.f("%d ent, %d BE", load.entityCount(), load.blockEntityCount()), ChatFormatting.WHITE))
            .append(sep())
            .append(text("T" + region.lastWorkerIndex(), ChatFormatting.DARK_AQUA));
        if (region.throttled()) {
            row.append(text(Lang.f(" throttled %s", region.rateLabel()), ChatFormatting.YELLOW));
            if (region.forcedRung() >= 0) {
                row.append(text(Lang.t(" (set by admin)"), ChatFormatting.GOLD));
            }
        }
        boolean sameLevel = index.levelKey().equals(source.getLevel().dimension().location().toString());
        return row.withStyle(style -> {
            style = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover));
            return sameLevel
                ? style.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,
                    "/tp @s " + blockX + " ~ " + blockZ))
                : style;
        });
    }

    // ---- phases ------------------------------------------------------------------------------

    static int phases(CommandSourceStack source) {
        send(source, header("phases"));
        int active = 0;
        for (PhaseStats.Snapshot phase : PhaseStats.snapshots()) {
            if (phase.workerCalls() == 0 && phase.mainCalls() == 0 && phase.failures() == 0) {
                continue;
            }
            active++;
            send(source, phaseRow(phase));
        }
        for (MainThreadBoundaries.Snapshot boundary : MainThreadBoundaries.snapshots()) {
            if (boundary.queued() != 0 || boundary.directCalls() != 0) {
                send(source, boundaryRow(boundary));
            }
        }
        return active;
    }

    private static MutableComponent boundaryRow(MainThreadBoundaries.Snapshot boundary) {
        boolean bad = !boundary.balanced() || boundary.queuedFailures() + boundary.directFailures() > 0;
        return text("» " + boundary.boundary().label(), ChatFormatting.DARK_AQUA)
            .append(text(Lang.f(" queued %d, replayed %d, direct %d, pending %d", boundary.queued(),
                boundary.replayed(), boundary.directCalls(), boundary.pending()),
                ChatFormatting.GRAY))
            .append(text(bad ? " ✘" : " ✔", bad ? ChatFormatting.RED : ChatFormatting.GREEN));
    }

    private static MutableComponent phaseRow(PhaseStats.Snapshot phase) {
        double workerAvg = phase.workerCalls() == 0 ? 0.0 : phase.workerNanos() / 1_000_000.0 / phase.workerCalls();
        double mainAvg = phase.mainCalls() == 0 ? 0.0 : phase.mainNanos() / 1_000_000.0 / phase.mainCalls();
        MutableComponent row = text(phase.phase().label() + " ", ChatFormatting.WHITE)
            .append(text(Lang.f("workers %.2f ms/call x%d", workerAvg, phase.workerCalls()),
                phase.workerCalls() == 0 ? ChatFormatting.DARK_GRAY : level(workerAvg * 10)));
        row.append(sep()).append(text(Lang.f("main %.2f ms/call x%d", mainAvg, phase.mainCalls()),
            phase.mainCalls() == 0 ? ChatFormatting.DARK_GRAY : level(mainAvg * 10)));
        row.append(sep()).append(text(Lang.f("peak %d", phase.maxConcurrent()), ChatFormatting.GRAY));
        if (phase.failures() > 0) {
            row.append(text(Lang.f(" %d FAILED", phase.failures()), ChatFormatting.RED));
        }
        return row;
    }

    // ---- balance and workers -----------------------------------------------------------------

    static int balance(CommandSourceStack source) {
        send(source, header("balance"));
        long changes = 0;
        long repacks = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            changes += index.planner().classChanges();
            repacks += index.planner().repacks();
        }
        send(source, label("Balancing", flag(RegionWorkers.balancing()))
            .append(sep()).append(text(Lang.f("class changes %d, repacks %d", changes, repacks), ChatFormatting.GRAY)));
        LoadBalancePlanner.Plan plan = RegionWorkers.lastPlan();
        if (plan == null) {
            send(source, text(Lang.t("No plan yet (needs 2+ regions ticking)"), ChatFormatting.GRAY));
            return 0;
        }
        ChatFormatting tone = plan.imbalance() > 1.5 ? ChatFormatting.YELLOW : ChatFormatting.GREEN;
        send(source, label("Last plan", text(Lang.f("%d task(s)", plan.groups().size()), ChatFormatting.WHITE))
            .append(sep()).append(label("imbalance", text(String.format("%.2fx", plan.imbalance()), tone))));
        for (LoadBalancePlanner.Group group : plan.groups()) {
            double groupMs = group.costNanos() / 1_000_000.0;
            send(source, text(Lang.t(group.heavy() ? "heavy " : "light "), group.heavy() ? ChatFormatting.RED : ChatFormatting.GREEN)
                .append(bar(groupMs))
                .append(text(String.format(" %.1f ms ", groupMs), level(groupMs)))
                .append(text(Lang.f("regions %s", group.regionIds()), ChatFormatting.GRAY)));
        }
        return plan.groups().size();
    }

    static int workers(CommandSourceStack source) {
        send(source, header("workers"));
        send(source, label("Pool", text(Lang.f("%d thread(s)", RegionWorkers.poolSize()), ChatFormatting.WHITE))
            .append(sep()).append(label("host cores",
                text(String.valueOf(Runtime.getRuntime().availableProcessors()), ChatFormatting.WHITE)))
            .append(sep()).append(label("in flight", text(String.valueOf(RegionWorkers.activeTasks()), ChatFormatting.WHITE))));
        if (RegionWorkers.scheduler() != null) {
        }
        send(source, text("/wcpu workers <N|all|auto>", ChatFormatting.DARK_GRAY));
        return RegionWorkers.poolSize();
    }

    static int setWorkers(CommandSourceStack source, int threads) {
        RegionWorkers.resize(threads);
        send(source, header("workers").append(text(Lang.f(" -> %d thread(s)", RegionWorkers.poolSize()), ChatFormatting.GREEN)));
        return RegionWorkers.poolSize();
    }

    static int setBalancing(CommandSourceStack source, boolean on) {
        RegionWorkers.setBalancing(on);
        send(source, header("balance").append(text(" -> ", ChatFormatting.GRAY)).append(flag(on)));
        return 1;
    }
}
