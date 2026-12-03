package org.texboobcat.wcpu.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.texboobcat.wcpu.Wcpu;

import java.util.ArrayList;
import java.util.List;

// Top-down colours of loaded chunks for the region monitor background.
public record MapTilesPayload(String dimension, List<Tile> tiles) implements CustomPacketPayload {

    // Samples along one chunk side.
    public static final int SIDE = 8;
    public static final Type<MapTilesPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(Wcpu.MODID, "monitor_tiles"));
    public static final StreamCodec<RegistryFriendlyByteBuf, MapTilesPayload> STREAM_CODEC =
        StreamCodec.ofMember(MapTilesPayload::write, MapTilesPayload::read);

    private void write(RegistryFriendlyByteBuf buffer) {
        buffer.writeUtf(this.dimension);
        buffer.writeVarInt(this.tiles.size());
        for (Tile tile : this.tiles) {
            buffer.writeLong(tile.chunk());
            buffer.writeByteArray(tile.colors());
        }
    }

    private static MapTilesPayload read(RegistryFriendlyByteBuf buffer) {
        String dimension = buffer.readUtf();
        int count = buffer.readVarInt();
        if (count < 0 || count > MonitorRequestPayload.MAX_CHUNKS) {
            throw new IllegalArgumentException("invalid map tile count: " + count);
        }
        List<Tile> tiles = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            tiles.add(new Tile(buffer.readLong(), buffer.readByteArray(SIDE * SIDE * 2)));
        }
        return new MapTilesPayload(dimension, tiles);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    // Two bytes per sample: map colour id, then shade (0 darker, 1 normal, 2 lighter).
    // An empty array means the chunk has never been generated.
    public record Tile(long chunk, byte[] colors) {
    }
}
