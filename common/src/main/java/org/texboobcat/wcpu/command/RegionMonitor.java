package org.texboobcat.wcpu.command;

import dev.architectury.networking.NetworkManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import org.texboobcat.wcpu.network.MapTilesPayload;
import org.texboobcat.wcpu.network.MonitorRequestPayload;
import org.texboobcat.wcpu.network.RegionVisualizationPayload;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionSectionPos;
import org.texboobcat.wcpu.region.RegionTracker;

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

    private RegionMonitor() {
    }

    private static final class View {
        private String dimension;
        private boolean plots;
        private long lastTiles = Long.MIN_VALUE / 2;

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
        if (level.getGameTime() % 50 != 0) {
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
        LevelRegionIndex index = RegionTracker.index(level);
        if (index == null || chunks.length == 0 || now - view.lastTiles < MIN_TILE_INTERVAL_TICKS) {
            return;
        }
        view.lastTiles = now;
        List<MapTilesPayload.Tile> tiles = new ArrayList<>();
        for (long packed : chunks) {
            ChunkPos pos = new ChunkPos(packed);
            // Only chunks that belong to a region, and never a load or a wait.
            byte[] colors = index.regionForChunk(pos) == null ? null : sample(level, pos);
            if (colors != null) {
                tiles.add(new MapTilesPayload.Tile(packed, colors));
            }
        }
        if (!tiles.isEmpty()) {
            NetworkManager.sendToPlayer(player, new MapTilesPayload(view.dimension, tiles));
        }
    }

    // A region may be ticking while its chunk is read. Waiting for it would slow exactly the
    // region being inspected, so a failed read just drops the tile and the client asks again.
    private static byte[] sample(ServerLevel level, ChunkPos pos) {
        try {
            LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
            return chunk == null ? null : colors(level, chunk);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static byte[] colors(ServerLevel level, LevelChunk chunk) {
        int side = MapTilesPayload.SIDE;
        int step = 16 / side;
        byte[] colors = new byte[side * side * 2];
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = 0; x < side; x++) {
            int north = Integer.MIN_VALUE;
            for (int z = 0; z < side; z++) {
                MapColor color = surface(level, chunk, cursor, x * step, z * step);
                int height = cursor.getY();
                int offset = (z * side + x) * 2;
                colors[offset] = (byte) color.id;
                colors[offset + 1] = shade(north, height);
                north = height;
            }
        }
        return colors;
    }

    private static byte shade(int north, int height) {
        if (north == Integer.MIN_VALUE || height == north) {
            return 1;
        }
        return (byte) (height > north ? 2 : 0);
    }

    // Leaves the cursor on the block whose colour is returned.
    private static MapColor surface(ServerLevel level, LevelChunk chunk,
                                    BlockPos.MutableBlockPos cursor, int localX, int localZ) {
        int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, localX, localZ);
        cursor.set(chunk.getPos().getMinBlockX() + localX, y,
            chunk.getPos().getMinBlockZ() + localZ);
        if (level.dimensionType().hasCeiling()) {
            skipRoof(level, chunk, cursor);
        }
        MapColor color = MapColor.NONE;
        while (color == MapColor.NONE && cursor.getY() >= level.getMinBuildHeight()) {
            color = chunk.getBlockState(cursor).getMapColor(chunk, cursor);
            if (color == MapColor.NONE) {
                cursor.move(0, -1, 0);
            }
        }
        return color;
    }

    // Under a ceiling, moves down to the first air gap so that the floor below it is drawn.
    private static void skipRoof(ServerLevel level, LevelChunk chunk,
                                 BlockPos.MutableBlockPos cursor) {
        cursor.setY(Math.min(cursor.getY(), level.getMinBuildHeight() + 120));
        while (cursor.getY() > level.getMinBuildHeight() && !chunk.getBlockState(cursor).isAir()) {
            cursor.move(0, -1, 0);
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
            dimensions, cells));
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
}
