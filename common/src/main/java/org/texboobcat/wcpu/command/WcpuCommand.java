package org.texboobcat.wcpu.command;

import com.mojang.brigadier.CommandDispatcher;
import dev.architectury.networking.NetworkManager;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.joml.Vector3f;
import org.texboobcat.wcpu.Config;
import org.texboobcat.wcpu.network.RegionVisualizationPayload;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.PhaseStats;
import org.texboobcat.wcpu.region.MainThreadBoundaries;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionSectionPos;
import org.texboobcat.wcpu.region.RegionTickState;
import org.texboobcat.wcpu.region.RegionTracker;
import org.texboobcat.wcpu.region.RegionWorkers;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

// Inspection commands.
//
// /wcpu regions is the visible proof that partitioning matches the world; it is what
// the region benchmark checks before measuring anything.
public final class WcpuCommand {

    private static final int MAX_REGIONS_SHOWN = 8;
    private static final Set<UUID> VISUALIZERS = new HashSet<>();
    private static final Set<UUID> MONITORS = new HashSet<>();
    private static final DustParticleOptions CHUNK_PARTICLE = new DustParticleOptions(
        new Vector3f(1.0F, 1.0F, 1.0F), 2.0F);
    private static final DustParticleOptions IDLE_PARTICLE = dust(0.45F, 0.45F, 0.45F);
    private static final DustParticleOptions[] WORKER_PARTICLES = {
        dust(1.0F, 0.2F, 0.2F), dust(0.2F, 1.0F, 0.2F),
        dust(0.25F, 0.45F, 1.0F), dust(1.0F, 0.85F, 0.15F),
        dust(1.0F, 0.2F, 1.0F), dust(0.1F, 1.0F, 1.0F),
        dust(1.0F, 0.5F, 0.1F), dust(0.65F, 1.0F, 0.1F),
        dust(0.55F, 0.25F, 1.0F), dust(1.0F, 0.35F, 0.65F),
        dust(0.1F, 0.75F, 0.55F), dust(0.2F, 0.75F, 1.0F),
        dust(0.75F, 0.55F, 0.1F), dust(0.4F, 1.0F, 0.55F),
        dust(0.75F, 0.2F, 0.85F), dust(1.0F, 0.4F, 0.3F)
    };

    private WcpuCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("wcpu")
            .requires(source -> source.hasPermission(2))
            .then(WcpuConfigCommand.node())
            .then(WcpuConfigCommand.languageNode())
            .then(WcpuThrottleCommand.node())
            .then(WcpuSpecialCommand.node())
            .then(WcpuSplitCommand.node())
            .then(Commands.literal("status")
                .executes(ctx -> WcpuReport.status(ctx.getSource())))
            .then(Commands.literal("regions")
                .executes(ctx -> WcpuReport.regions(ctx.getSource(), false))
                .then(Commands.literal("all")
                    .executes(ctx -> WcpuReport.regions(ctx.getSource(), true)))
                .then(Commands.literal("raw")
                    .executes(ctx -> regions(ctx.getSource(), false)))
                .then(Commands.literal("verbose")
                    .executes(ctx -> WcpuVerboseReport.regions(ctx.getSource()))))
            .then(Commands.literal("balance")
                .executes(ctx -> WcpuReport.balance(ctx.getSource()))
                .then(Commands.literal("on")
                    .executes(ctx -> WcpuReport.setBalancing(ctx.getSource(), true)))
                .then(Commands.literal("off")
                    .executes(ctx -> WcpuReport.setBalancing(ctx.getSource(), false))))
            .then(Commands.literal("workers")
                .executes(ctx -> WcpuReport.workers(ctx.getSource()))
                .then(Commands.literal("all")
                    .executes(ctx -> WcpuReport.setWorkers(ctx.getSource(),
                        Runtime.getRuntime().availableProcessors())))
                .then(Commands.literal("auto")
                    .executes(ctx -> WcpuReport.setWorkers(ctx.getSource(), 0)))
                .then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 64))
                    .executes(ctx -> WcpuReport.setWorkers(ctx.getSource(),
                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "count")))))
            .then(Commands.literal("violations")
                .executes(ctx -> WcpuVerboseReport.violations(ctx.getSource()))
                .then(Commands.literal("clear")
                    .executes(ctx -> WcpuVerboseReport.violationsCleared(ctx.getSource()))))
            .then(Commands.literal("phases")
                .executes(ctx -> WcpuReport.phases(ctx.getSource()))
                .then(Commands.literal("raw")
                    .executes(ctx -> phases(ctx.getSource()))))
            .then(Commands.literal("map")
                .executes(ctx -> openMonitor(ctx.getSource())))
            .then(Commands.literal("visualize")
                .executes(ctx -> toggleVisualization(ctx.getSource()))
                .then(Commands.literal("on")
                    .executes(ctx -> setVisualization(ctx.getSource(), true)))
                .then(Commands.literal("off")
                    .executes(ctx -> setVisualization(ctx.getSource(), false)))));
    }

    private static int regions(CommandSourceStack source, boolean verbose) {
        if (!Config.regionsEnabled) {
            source.sendSuccess(() -> Component.literal("wcpu: region tracking is disabled"), false);
            return 0;
        }

        List<String> lines = new ArrayList<>();
        lines.add("execution: " + executionMode());
        sendStorageSummary(lines);
        sendDeferredSummary(lines);
        lines.add("autosave: " + RegionTracker.deferredAutosaves()
            + " busy-region attempt(s) deferred");

        int totalRegions = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            totalRegions += sendIndexSummary(lines, index, verbose);
        }

        lines.add("total: " + totalRegions + " region(s)");
        sendLines(source, lines);
        return totalRegions;
    }

    static String executionMode() {
        if (!Config.parallelTicking) {
            return "serial (regions.parallelTicking=false)";
        }
        if (!Config.parallelTickingConfigured()) {
            return "serial (shardEntityStorage and threadLocalRandom are required)";
        }
        if (!RegionTracker.parallelAllowed()) {
            return "serial - DEGRADED: " + RegionTracker.degradeReason();
        }
        if (!RegionWorkers.isRunning()) {
            return "serial (workers not running)";
        }
        return (Config.asyncRegionLoops ? "async (independent region loops)" : "staged (barrier)")
            + " on " + RegionWorkers.poolSize() + " worker(s), direct chunk reads "
            + (Config.directWorkerChunkReads ? "on" : "off");
    }

    private static void sendStorageSummary(List<String> lines) {
        // Reported so the differential storage check can tell which build it is talking to
        // rather than trusting the config file it was pointed at.
        StringBuilder storage = new StringBuilder("storage: shardEntityStorage=")
            .append(Config.shardEntityStorage);
        if (Config.shardEntityStorage) {
            storage.append(", ")
                .append(org.texboobcat.wcpu.region.RegionShardedEntityStorage.liveInstances())
                .append(" storage(s), ")
                .append(org.texboobcat.wcpu.region.RegionShardedEntityStorage.totalShards())
                .append(" shard(s)");
        }
        lines.add(storage.toString());
    }

    private static void sendDeferredSummary(List<String> lines) {
        // Reported because deferral silently ceasing looks exactly like deferral working.
        long callbacksDeferred = 0;
        long callbacksReplayed = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            callbacksDeferred += index.deferredCallbacks().deferredCount();
            callbacksReplayed += index.deferredCallbacks().replayedCount();
        }
        lines.add(String.format(
            "deferred to main thread: %d/%d entity callback(s), %d/%d level write(s) replayed",
            callbacksReplayed, callbacksDeferred,
            org.texboobcat.wcpu.region.DeferredMainThreadWork.replayedCount(),
            org.texboobcat.wcpu.region.DeferredMainThreadWork.deferredCount()));
    }

    private static int sendIndexSummary(List<String> lines, LevelRegionIndex index,
                                        boolean verbose) {
        List<Region> regions = new ArrayList<>(index.regionizer().regions());
        regions.sort(Comparator.comparingInt(Region::sectionCount).reversed());

        lines.add(String.format(
            "%s: %d region(s), %d ticking chunk(s), update %.3f ms, "
                + "verify %.3f ms (peak %.3f, drift %d)",
            index.levelKey(),
            index.regionizer().regionCount(),
            index.tickingChunkCount(),
            index.lastUpdateNanos() / 1_000_000.0,
            index.lastVerifyNanos() / 1_000_000.0,
            index.peakVerifyNanos() / 1_000_000.0,
            index.discrepancies()));

        int shift = index.regionizer().sectionShift();
        lines.add(String.format(
            "  sectionShift=%d (%dx%d chunks), mergeRadius=%d, merges=%d, splits=%d",
            shift,
            1 << shift,
            1 << shift,
            index.regionizer().mergeRadius(),
            index.regionizer().mergeCount(),
            index.regionizer().splitCount()));

        lines.add(String.format(
            "  entities: scoped=%s, %.3f ms total, %d orphan(s), %d misplaced (repaired)",
            Config.scopedEntityTicking,
            index.lastEntityTickNanos() / 1_000_000.0,
            index.orphanEntityCount(),
            index.entityDiscrepancies()));

        lines.add(String.format(
            "  blockentities: scoped=%s, %.3f ms grouping, %d orphan(s)",
            Config.scopedBlockEntityTicking,
            index.lastBlockEntityGroupNanos() / 1_000_000.0,
            index.orphanBlockEntityCount()));

        lines.add(String.format(
            "  throttle: %s, budget floor %.1f ms, %d region(s) throttled",
            Config.adaptiveThrottling ? "on" : "off",
            Config.regionBudgetMillis,
            index.lastThrottledRegions()));

        lines.add(String.format(
            "  parallel: %d region(s) dispatched, %d still busy (skipped), "
                + "%d unavailable-chunk miss(es)",
            index.lastParallelRegions(),
            index.lastSkippedRegions(),
            RegionTracker.unavailableChunks()));

        int shown = 0;
        for (Region region : regions) {
            if (!verbose && shown >= MAX_REGIONS_SHOWN) {
                int remaining = regions.size() - shown;
                lines.add("  ... " + remaining + " more");
                break;
            }
            shown++;
            sendRegionSummary(lines, index, region, shift);
        }
        return regions.size();
    }

    private static void sendRegionSummary(List<String> lines, LevelRegionIndex index,
                                          Region region, int shift) {
        long anySection = region.sections().iterator().nextLong();
        // section coord -> chunk coord -> block coord
        int blockX = RegionSectionPos.x(anySection) << (shift + 4);
        int blockZ = RegionSectionPos.z(anySection) << (shift + 4);
        RegionTickState state = index.stateFor(region);
        int entities = state == null ? 0 : state.entityCount();
        int blockEntities = state == null ? 0 : state.blockEntityCount();
        lines.add(String.format(
            "  region#%d: %d section(s), %d entity(s) %.3f ms, %d blockentity(s) %.3f ms, "
                + "%s rate (%.1f TPS), near [%d, %d], last %s",
            region.id(), region.sectionCount(),
            entities, region.lastTickNanos() / 1_000_000.0,
            blockEntities, region.lastBlockEntityNanos() / 1_000_000.0,
            region.rateLabel(), region.rateTps(),
            blockX, blockZ, region.lastThreadName()));
    }

    private static int phases(CommandSourceStack source) {
        List<String> lines = new ArrayList<>();
        int activePhases = sendPhaseStats(lines) + sendBoundaryStats(lines);

        int callbackPending = 0;
        int callbackPeak = 0;
        int blockEventPending = 0;
        int blockEventPeak = 0;
        for (LevelRegionIndex index : RegionTracker.indexes()) {
            callbackPending += index.deferredCallbacks().pendingCount();
            callbackPeak += index.deferredCallbacks().peakPendingCount();
            blockEventPending += index.blockEvents().pendingCount();
            blockEventPeak += index.blockEvents().peakPendingCount();
        }
        int pending = callbackPending
            + org.texboobcat.wcpu.region.DeferredMainThreadWork.pendingCount();
        int peak = callbackPeak
            + org.texboobcat.wcpu.region.DeferredMainThreadWork.peakPendingCount();
        lines.add(String.format(
            "deferred queues: %d pending, peak %d; parallel=%s, unavailable chunks=%d",
            pending, peak, RegionTracker.parallelAllowed(), RegionTracker.unavailableChunks()));
        final int eventPending = blockEventPending;
        final int eventPeak = blockEventPeak;
        lines.add(String.format(
            "block-event queues: %d pending, peak %d", eventPending, eventPeak));
        org.texboobcat.wcpu.region.ParallelNaturalSpawner.Stats spawning =
            org.texboobcat.wcpu.region.ParallelNaturalSpawner.stats();
        lines.add(String.format(
            "spawn reservations: %d committed + %d rolled back / %d reserved, "
                + "%d rejected, %d pending (peak %d), cap violations %d, failures %d; %s",
            spawning.committed(), spawning.rolledBack(), spawning.reserved(),
            spawning.rejected(), spawning.outstanding(), spawning.peakOutstanding(),
            spawning.capViolations(), spawning.failures(),
            org.texboobcat.wcpu.region.ParallelNaturalSpawner.parallelAllowed()
                ? "parallel"
                : "serial fallback: "
                    + org.texboobcat.wcpu.region.ParallelNaturalSpawner.degradeReason()));
        sendLines(source, lines);
        return activePhases;
    }

    private static int sendPhaseStats(List<String> lines) {
        int active = 0;
        for (PhaseStats.Snapshot phase : PhaseStats.snapshots()) {
            if (phase.workerCalls() == 0 && phase.mainCalls() == 0 && phase.failures() == 0) {
                continue;
            }
            active++;
            lines.add(String.format(
                "%s: worker %d/%.3f ms, main %d/%.3f ms, peak %d, active %d, "
                    + "wait %.3f ms, failures %d",
                phase.phase().label(), phase.workerCalls(), phase.workerNanos() / 1_000_000.0,
                phase.mainCalls(), phase.mainNanos() / 1_000_000.0,
                phase.maxConcurrent(), phase.active(), phase.waitNanos() / 1_000_000.0,
                phase.failures()));
        }
        return active;
    }

    private static int sendBoundaryStats(List<String> lines) {
        int active = 0;
        for (MainThreadBoundaries.Snapshot boundary : MainThreadBoundaries.snapshots()) {
            if (boundary.queued() == 0 && boundary.directCalls() == 0
                && boundary.queuedFailures() == 0 && boundary.directFailures() == 0) {
                continue;
            }
            active++;
            lines.add(String.format(
                "boundary %s: queued %d, replayed %d, direct %d, pending %d, "
                    + "main %.3f ms, failures %d/%d, balanced=%s, last %s",
                boundary.boundary().label(), boundary.queued(), boundary.replayed(),
                boundary.directCalls(), boundary.pending(),
                boundary.mainNanos() / 1_000_000.0, boundary.queuedFailures(),
                boundary.directFailures(), boundary.balanced(), boundary.lastSource()));
        }
        return active;
    }

    private static void sendLines(CommandSourceStack source, List<String> lines) {
        String response = String.join("\n", lines);
        source.sendSuccess(() -> Component.literal(response), false);
    }

    private static int openMonitor(CommandSourceStack source)
        throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        if (!NetworkManager.canPlayerReceive(player, RegionVisualizationPayload.TYPE)) {
            source.sendFailure(Component.literal("wcpu: the region monitor requires the WCPU client mod"));
            return 0;
        }
        LevelRegionIndex index = RegionTracker.index(player.serverLevel());
        if (index == null) {
            source.sendFailure(Component.literal("wcpu: region tracking is not available in this dimension"));
            return 0;
        }
        // The monitor is a separate client UI, not the legacy HUD/world visualizer.
        if (VISUALIZERS.remove(player.getUUID())) {
            NetworkManager.sendToPlayer(player, RegionVisualizationPayload.disabled());
        }
        MONITORS.add(player.getUUID());
        ChunkPos chunk = player.chunkPosition();
        Region region = index.regionForChunk(chunk);
        NetworkManager.sendToPlayer(player, visualizationSnapshot(index, chunk, region, true, true));
        return 1;
    }

    private static int toggleVisualization(CommandSourceStack source)
        throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        return setVisualization(source, !VISUALIZERS.contains(player.getUUID()));
    }

    private static int setVisualization(CommandSourceStack source, boolean enabled)
        throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        if (enabled) {
            MONITORS.remove(player.getUUID());
            VISUALIZERS.add(player.getUUID());
        } else {
            MONITORS.remove(player.getUUID());
            VISUALIZERS.remove(player.getUUID());
            player.displayClientMessage(Component.empty(), true);
            if (NetworkManager.canPlayerReceive(player, RegionVisualizationPayload.TYPE)) {
                NetworkManager.sendToPlayer(player, RegionVisualizationPayload.disabled());
            }
        }
        String backend = enabled
            ? NetworkManager.canPlayerReceive(player, RegionVisualizationPayload.TYPE)
                ? " (GPU overlay)" : " (particle fallback)"
            : "";
        source.sendSuccess(() -> Component.literal(
            "wcpu: region visualization " + (enabled ? "enabled" : "disabled") + backend), false);
        return 1;
    }

    // Modded clients get the GPU overlay; unmodified clients retain native particles.
    public static void tickVisualization(ServerLevel level) {
        if ((VISUALIZERS.isEmpty() && MONITORS.isEmpty()) || level.getGameTime() % 5 != 0) {
            return;
        }
        MONITORS.removeIf(uuid -> level.getServer().getPlayerList().getPlayer(uuid) == null);
        LevelRegionIndex index = RegionTracker.index(level);
        if (index == null) {
            return;
        }
        boolean monitorDue = level.getGameTime() % 50 == 0;
        for (ServerPlayer player : level.players()) {
            UUID playerId = player.getUUID();
            if (MONITORS.contains(playerId)) {
                if (!monitorDue) {
                    continue;
                }
                ChunkPos chunk = player.chunkPosition();
                Region region = index.regionForChunk(chunk);
                NetworkManager.sendToPlayer(player,
                    visualizationSnapshot(index, chunk, region, true, false));
            } else if (VISUALIZERS.contains(playerId)) {
                visualize(index, player);
            }
        }
    }

    private static void visualize(LevelRegionIndex index, ServerPlayer player) {
        ChunkPos chunk = player.chunkPosition();
        Region region = index.regionForChunk(chunk);
        boolean gpuOverlay = NetworkManager.canPlayerReceive(player, RegionVisualizationPayload.TYPE);
        if (gpuOverlay) {
            NetworkManager.sendToPlayer(player, visualizationSnapshot(index, chunk, region, false, false));
        }
        if (region == null) {
            player.displayClientMessage(Component.literal(String.format(
                "wcpu | chunk [%d, %d] | no active region (main thread)", chunk.x, chunk.z)),
                true);
            return;
        }

        int shift = index.regionizer().sectionShift();
        long cell = RegionSectionPos.fromChunk(chunk.x, chunk.z, shift);
        int cellSize = 1 << (shift + 4);
        int cellX = RegionSectionPos.x(cell) * cellSize;
        int cellZ = RegionSectionPos.z(cell) * cellSize;
        double y = Math.floor(player.getY()) + 0.05;
        if (!gpuOverlay) {
            DustParticleOptions regionParticle = region.lastWorkerIndex() < 0
                ? IDLE_PARTICLE
                : WORKER_PARTICLES[Math.floorMod(region.lastWorkerIndex(), WORKER_PARTICLES.length)];
            // Region: dense, large, with tall corner pillars so the zone reads from far away.
            // Chunk: the player's own chunk, white, with shorter pillars.
            drawSquare(player.serverLevel(), player, regionParticle, cellX, cellZ, cellSize, 2, y);
            drawPillars(player.serverLevel(), player, regionParticle, cellX, cellZ, cellSize, y, 24, 2);
            drawSquare(player.serverLevel(), player, CHUNK_PARTICLE,
                chunk.getMinBlockX(), chunk.getMinBlockZ(), 16, 1, y);
            drawPillars(player.serverLevel(), player, CHUNK_PARTICLE,
                chunk.getMinBlockX(), chunk.getMinBlockZ(), 16, y, 10, 1);
        }
        player.displayClientMessage(Component.literal(String.format(
            "wcpu | region #%d | last worker T%d (pooled) | chunk [%d, %d] | rate %s",
            region.id(), region.lastWorkerIndex(), chunk.x, chunk.z, region.rateLabel())), true);
    }

    private static RegionVisualizationPayload visualizationSnapshot(LevelRegionIndex index,
                                                                     ChunkPos playerChunk,
                                                                     Region currentRegion,
                                                                     boolean monitor,
                                                                     boolean openMonitor) {
        List<RegionVisualizationPayload.Cell> cells = new ArrayList<>();
        for (Region region : index.regionizer().regions()) {
            int worker = region.lastWorkerIndex();
            int divisor = region.displayDivisor();
            float millis = (region.lastTickNanos() + region.lastBlockEntityNanos()) / 1_000_000.0F;
            for (it.unimi.dsi.fastutil.longs.LongIterator iterator = region.sections().iterator();
                 iterator.hasNext(); ) {
                cells.add(new RegionVisualizationPayload.Cell(iterator.nextLong(), region.id(),
                    worker, divisor, millis));
            }
        }
        long playerCell = RegionSectionPos.fromChunk(playerChunk.x, playerChunk.z,
            index.regionizer().sectionShift());
        int playerCellX = RegionSectionPos.x(playerCell);
        int playerCellZ = RegionSectionPos.z(playerCell);
        cells.sort(Comparator.comparingLong(cell -> {
            long dx = (long) RegionSectionPos.x(cell.section()) - playerCellX;
            long dz = (long) RegionSectionPos.z(cell.section()) - playerCellZ;
            return dx * dx + dz * dz;
        }));
        if (cells.size() > RegionVisualizationPayload.MAX_CELLS) {
            cells = new ArrayList<>(cells.subList(0, RegionVisualizationPayload.MAX_CELLS));
        }
        return new RegionVisualizationPayload(true, index.regionizer().sectionShift(),
            currentRegion == null ? -1 : currentRegion.id(), index.lastParallelRegions(),
            index.regionizer().mergeCount(), index.regionizer().splitCount(),
            org.texboobcat.wcpu.Lang.code(), monitor, openMonitor, cells);
    }

    private static void drawSquare(ServerLevel level, ServerPlayer player,
                                   DustParticleOptions particle, int minX, int minZ,
                                   int size, int step, double y) {
        for (int offset = 0; offset <= size; offset += step) {
            sendParticle(level, player, particle, minX + offset, y, minZ);
            sendParticle(level, player, particle, minX + offset, y, minZ + size);
            sendParticle(level, player, particle, minX, y, minZ + offset);
            sendParticle(level, player, particle, minX + size, y, minZ + offset);
        }
    }

    // Vertical lines on the four corners of a square, from just under the player upward.
    private static void drawPillars(ServerLevel level, ServerPlayer player,
                                    DustParticleOptions particle, int minX, int minZ,
                                    int size, double y, int height, int step) {
        for (int up = -2; up <= height; up += step) {
            sendParticle(level, player, particle, minX, y + up, minZ);
            sendParticle(level, player, particle, minX + size, y + up, minZ);
            sendParticle(level, player, particle, minX, y + up, minZ + size);
            sendParticle(level, player, particle, minX + size, y + up, minZ + size);
        }
    }

    private static void sendParticle(ServerLevel level, ServerPlayer player,
                                     DustParticleOptions particle, double x, double y, double z) {
        level.sendParticles(player, particle, true, x, y, z, 1, 0.0, 0.0, 0.0, 0.0);
    }

    private static DustParticleOptions dust(float red, float green, float blue) {
        // Scale 3 (the particle cap is 4) so the lines stay visible from a distance.
        return new DustParticleOptions(new Vector3f(red, green, blue), 3.0F);
    }

}
