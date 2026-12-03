package org.texboobcat.wcpu.command;

import dev.architectury.networking.NetworkManager;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.storage.LevelResource;
import org.texboobcat.wcpu.network.MapTilesPayload;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

// Map colours of chunks: loaded ones from memory, other generated ones from their saved data.
// Nothing here loads, generates or waits for a chunk.
final class MonitorTiles {

    private static final byte[] EMPTY = new byte[0];

    private MonitorTiles() {
    }

    private interface Columns {
        int top(int x, int z);

        BlockState state(int x, int y, int z);
    }

    private record Bounds(int minY, int height, boolean ceiling) {
    }

    // A region may be ticking while its chunk is read. Waiting for it would slow exactly the
    // region being inspected, so a failed read just drops the tile and the client asks again.
    static MapTilesPayload.Tile loaded(ServerLevel level, LevelChunk chunk) {
        try {
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            Columns columns = new Columns() {
                @Override
                public int top(int x, int z) {
                    return chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                }

                @Override
                public BlockState state(int x, int y, int z) {
                    return chunk.getBlockState(cursor.set(chunk.getPos().getMinBlockX() + x, y,
                        chunk.getPos().getMinBlockZ() + z));
                }
            };
            return new MapTilesPayload.Tile(chunk.getPos().toLong(), colors(bounds(level), columns));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    // Reads on the IO thread, decodes on a background thread and replies on the server thread.
    static CompletableFuture<Void> saved(ServerPlayer player, ServerLevel level, String dimension,
                                         List<ChunkPos> chunks) {
        Path regions = DimensionType.getStorageFolder(level.dimension(),
            level.getServer().getWorldPath(LevelResource.ROOT)).resolve("region");
        HolderGetter<Block> blocks = level.holderLookup(Registries.BLOCK);
        Bounds bounds = bounds(level);
        List<CompletableFuture<MapTilesPayload.Tile>> reads = new ArrayList<>();
        for (ChunkPos pos : chunks) {
            // Reading through a missing region file would create it.
            Path file = regions.resolve("r." + pos.getRegionX() + "." + pos.getRegionZ() + ".mca");
            if (!Files.exists(file)) {
                reads.add(CompletableFuture.completedFuture(
                    new MapTilesPayload.Tile(pos.toLong(), EMPTY)));
                continue;
            }
            reads.add(level.getChunkSource().chunkMap.read(pos).thenApplyAsync(
                    tag -> new MapTilesPayload.Tile(pos.toLong(),
                        tag.map(data -> decode(data, blocks, bounds)).orElse(EMPTY)),
                    Util.backgroundExecutor())
                .exceptionally(failure -> new MapTilesPayload.Tile(pos.toLong(), EMPTY)));
        }
        return CompletableFuture.allOf(reads.toArray(CompletableFuture[]::new)).thenRunAsync(
            () -> NetworkManager.sendToPlayer(player, new MapTilesPayload(dimension,
                reads.stream().map(CompletableFuture::join).toList())),
            level.getServer());
    }

    private static Bounds bounds(ServerLevel level) {
        return new Bounds(level.getMinBuildHeight(), level.getHeight(),
            level.dimensionType().hasCeiling());
    }

    private static byte[] decode(CompoundTag data, HolderGetter<Block> blocks, Bounds bounds) {
        long[] heights = data.getCompound("Heightmaps").getLongArray("WORLD_SURFACE");
        if (!data.getString("Status").endsWith("full") || heights.length == 0) {
            return EMPTY;
        }
        SimpleBitStorage tops = new SimpleBitStorage(Mth.ceillog2(bounds.height() + 1), 256, heights);
        Map<Integer, Section> sections = new HashMap<>();
        ListTag list = data.getList("sections", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag section = list.getCompound(i);
            if (section.contains("block_states", Tag.TAG_COMPOUND)) {
                sections.put((int) section.getByte("Y"),
                    section(section.getCompound("block_states"), blocks));
            }
        }
        return colors(bounds, new Columns() {
            @Override
            public int top(int x, int z) {
                return tops.get(z << 4 | x) - 1 + bounds.minY();
            }

            @Override
            public BlockState state(int x, int y, int z) {
                Section section = sections.get(y >> 4);
                return section == null ? Blocks.AIR.defaultBlockState()
                    : section.get((y & 15) << 8 | z << 4 | x);
            }
        });
    }

    private record Section(List<BlockState> palette, SimpleBitStorage indices) {
        private BlockState get(int index) {
            return this.palette.get(this.indices == null ? 0 : this.indices.get(index));
        }
    }

    private static Section section(CompoundTag states, HolderGetter<Block> blocks) {
        ListTag entries = states.getList("palette", Tag.TAG_COMPOUND);
        List<BlockState> palette = new ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            palette.add(NbtUtils.readBlockState(blocks, entries.getCompound(i)));
        }
        long[] data = states.getLongArray("data");
        return new Section(palette, data.length == 0 ? null
            : new SimpleBitStorage(Math.max(4, Mth.ceillog2(palette.size())), 4096, data));
    }

    private static byte[] colors(Bounds bounds, Columns columns) {
        int side = MapTilesPayload.SIDE;
        int step = 16 / side;
        byte[] colors = new byte[side * side * 2];
        for (int x = 0; x < side; x++) {
            int north = Integer.MIN_VALUE;
            for (int z = 0; z < side; z++) {
                int y = surface(bounds, columns, x * step, z * step);
                int offset = (z * side + x) * 2;
                colors[offset] = (byte) color(bounds, columns, x * step, y, z * step).id;
                colors[offset + 1] = shade(north, y);
                north = y;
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

    // Height of the topmost coloured block; under a ceiling, of the floor below the first air gap.
    private static int surface(Bounds bounds, Columns columns, int x, int z) {
        int y = columns.top(x, z);
        if (bounds.ceiling()) {
            y = Math.min(y, bounds.minY() + 120);
            while (y > bounds.minY() && !columns.state(x, y, z).isAir()) {
                y--;
            }
        }
        while (y > bounds.minY() && color(bounds, columns, x, y, z) == MapColor.NONE) {
            y--;
        }
        return y;
    }

    private static MapColor color(Bounds bounds, Columns columns, int x, int y, int z) {
        if (y < bounds.minY()) {
            return MapColor.NONE;
        }
        return columns.state(x, y, z).getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }
}
