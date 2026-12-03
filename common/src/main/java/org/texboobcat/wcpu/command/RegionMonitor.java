package org.texboobcat.wcpu.command;

import dev.architectury.networking.NetworkManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.texboobcat.wcpu.network.MapTilesPayload;
import org.texboobcat.wcpu.network.MonitorRequestPayload;
import org.texboobcat.wcpu.network.RegionVisualizationPayload;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionSectionPos;
import org.texboobcat.wcpu.region.RegionTracker;
import org.texboobcat.wcpu.region.RegionWorkers;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Server side of the region monitor. Everything here runs on the server thread.
public final class RegionMonitor {

    private static final int PLOT_BLOCK_THRESHOLD = 10_000_000;
    private static final long MIN_TILE_INTERVAL_TICKS = 4;
    private static final Map<UUID, View> VIEWS = new HashMap<>();
    // Ticks between snapshots; also the window over which worker load is measured.
    private static final int SNAPSHOT_TICKS = 20;
    private static long[] busyBefore = new long[0];
    private static long measuredAt;
    private static List<Float> workerLoads = List.of();

    private RegionMonitor() {
    }

    private static final class View {
        private String dimension;
        private boolean plots;
        private long lastTiles = Long.MIN_VALUE / 2;
        private volatile boolean reading;

        private View(String dimension) {
            this.dimension = dimension;
        }
    }

    static boolean watching(UUID player) {
        return VIEWS.containsKey(player);
    }

    static boolean empty() {
        return VIEWS.isEmpty();
    }

    static void close(UUID player) {
        VIEWS.remove(player);
    }

    static void open(ServerPlayer player) {
        View view = new View(dimensionName(player.serverLevel()));
        VIEWS.put(player.getUUID(), view);
        send(player, view, true);
    }

    static void tick(ServerLevel level) {
        VIEWS.keySet().removeIf(uuid -> level.getServer().getPlayerList().getPlayer(uuid) == null);
        if (level.getGameTime() % SNAPSHOT_TICKS != 0) {
            return;
        }
        for (ServerPlayer player : level.players()) {
            View view = VIEWS.get(player.getUUID());
            if (view != null) {
                send(player, view, false);
            }
        }
    }

    public static void handle(ServerPlayer player, MonitorRequestPayload request) {
        View view = VIEWS.get(player.getUUID());
        // Only a monitor opened by the command is served, and only while permission remains.
        if (view == null || request.close() || !player.hasPermissions(2)) {
            VIEWS.remove(player.getUUID());
            return;
        }
        ServerLevel level = level(player.server, request.dimension());
        if (level == null) {
            return;
        }
        if (!view.dimension.equals(request.dimension()) || view.plots != request.plots()) {
            view.dimension = request.dimension();
            view.plots = request.plots();
            send(player, view, false);
        }
        sendTiles(player, view, level, request.chunks());
    }

    private static void sendTiles(ServerPlayer player, View view, ServerLevel level, long[] chunks) {
        long now = player.server.getTickCount();
        if (chunks.length == 0 || now - view.lastTiles < MIN_TILE_INTERVAL_TICKS) {
            return;
        }
        view.lastTiles = now;
        List<MapTilesPayload.Tile> tiles = new ArrayList<>();
        List<ChunkPos> unloaded = new ArrayList<>();
        collect(view, level, chunks, tiles, unloaded);
        if (!tiles.isEmpty()) {
            NetworkManager.sendToPlayer(player, new MapTilesPayload(view.dimension, tiles));
        }
        // One disk batch at a time per viewer; the client asks again for what is skipped.
        if (!view.reading && !unloaded.isEmpty()) {
            view.reading = true;
            MonitorTiles.saved(player, level, view.dimension, unloaded)
                .whenComplete((done, failure) -> view.reading = false);
        }
    }

    // Samples the loaded chunks and lists those that have to come from disk.
    private static void collect(View view, ServerLevel level, long[] chunks,
                                List<MapTilesPayload.Tile> tiles, List<ChunkPos> unloaded) {
        LevelRegionIndex index = RegionTracker.index(level);
        for (long packed : chunks) {
            ChunkPos pos = new ChunkPos(packed);
            // Plot chunks are only shown while they belong to a region.
            if (view.plots && (index == null || index.regionForChunk(pos) == null)) {
                continue;
            }
            LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
            if (chunk == null) {
                if (!view.plots) {
                    unloaded.add(pos);
                }
                continue;
            }
            MapTilesPayload.Tile tile = MonitorTiles.loaded(level, chunk);
            if (tile != null) {
                tiles.add(tile);
            }
        }
    }

    private static String dimensionName(ServerLevel level) {
        return level.dimension().location().toString();
    }

    private static ServerLevel level(MinecraftServer server, String dimension) {
        for (ServerLevel level : server.getAllLevels()) {
            if (dimensionName(level).equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    private static boolean isPlot(long section, int shift) {
        long sectionBlocks = 16L << shift;
        return Math.abs(RegionSectionPos.x(section) * sectionBlocks) >= PLOT_BLOCK_THRESHOLD
            || Math.abs(RegionSectionPos.z(section) * sectionBlocks) >= PLOT_BLOCK_THRESHOLD;
    }

    private static void send(ServerPlayer player, View view, boolean open) {
        ServerLevel level = level(player.server, view.dimension);
        LevelRegionIndex index = level == null ? null : RegionTracker.index(level);
        if (index == null) {
            return;
        }
        int shift = index.regionizer().sectionShift();
        Region current = level == player.serverLevel()
            ? index.regionForChunk(player.chunkPosition()) : null;
        List<RegionVisualizationPayload.Cell> cells = cells(player, view, level, index);
        List<String> dimensions = dimensions(player.server);
        NetworkManager.sendToPlayer(player, new RegionVisualizationPayload(true, shift,
            current == null ? -1 : current.id(), index.lastParallelRegions(),
            index.regionizer().mergeCount(), index.regionizer().splitCount(),
            org.texboobcat.wcpu.Lang.code(), true, open, view.dimension, view.plots,
            dimensions, workerLoads(), cells));
    }

    // Filtered by tab before the cap, so distant plots are not cut off by nearby sections.
    private static List<RegionVisualizationPayload.Cell> cells(ServerPlayer player, View view,
                                                               ServerLevel level,
                                                               LevelRegionIndex index) {
        int shift = index.regionizer().sectionShift();
        List<RegionVisualizationPayload.Cell> cells = new ArrayList<>(
            WcpuCommand.regionCells(index).stream()
                .filter(cell -> isPlot(cell.section(), shift) == view.plots)
                .toList());
        if (level == player.serverLevel() && !view.plots) {
            ChunkPos chunk = player.chunkPosition();
            long own = RegionSectionPos.fromChunk(chunk.x, chunk.z, shift);
            cells.sort(Comparator.comparingLong(cell -> {
                long dx = (long) RegionSectionPos.x(cell.section()) - RegionSectionPos.x(own);
                long dz = (long) RegionSectionPos.z(cell.section()) - RegionSectionPos.z(own);
                return dx * dx + dz * dz;
            }));
        }
        return cells.size() > RegionVisualizationPayload.MAX_CELLS
            ? cells.subList(0, RegionVisualizationPayload.MAX_CELLS) : cells;
    }

    private static List<String> dimensions(MinecraftServer server) {
        List<String> result = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            if (RegionTracker.index(level) != null) {
                result.add(dimensionName(level));
            }
        }
        return result;
    }

    // Share of the last window each worker spent in region tasks, shared by all viewers.
    private static List<Float> workerLoads() {
        long now = System.nanoTime();
        int size = RegionWorkers.isRunning() ? RegionWorkers.poolSize() : 0;
        if (size == busyBefore.length && now - measuredAt < SNAPSHOT_TICKS * 25_000_000L) {
            return workerLoads;
        }
        long[] busy = new long[size];
        List<Float> loads = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            busy[i] = RegionWorkers.scheduler().busyNanos(i);
            long before = i < busyBefore.length ? busyBefore[i] : busy[i];
            loads.add((float) Math.max(0.0, Math.min(1.0,
                (double) (busy[i] - before) / Math.max(1L, now - measuredAt))));
        }
        busyBefore = busy;
        measuredAt = now;
        workerLoads = loads;
        return loads;
    }
}
