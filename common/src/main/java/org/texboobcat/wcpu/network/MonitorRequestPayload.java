package org.texboobcat.wcpu.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.texboobcat.wcpu.Wcpu;

// What the open region monitor is looking at, plus the map chunks it still needs.
public record MonitorRequestPayload(boolean close, String dimension, boolean plots,
                                    long[] chunks) implements CustomPacketPayload {

    public static final int MAX_CHUNKS = 128;
    public static final Type<MonitorRequestPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(Wcpu.MODID, "monitor_request"));
    public static final StreamCodec<RegistryFriendlyByteBuf, MonitorRequestPayload> STREAM_CODEC =
        StreamCodec.ofMember(MonitorRequestPayload::write, MonitorRequestPayload::read);

    private void write(RegistryFriendlyByteBuf buffer) {
        buffer.writeBoolean(this.close);
        buffer.writeUtf(this.dimension);
        buffer.writeBoolean(this.plots);
        buffer.writeLongArray(this.chunks);
    }

    private static MonitorRequestPayload read(RegistryFriendlyByteBuf buffer) {
        return new MonitorRequestPayload(buffer.readBoolean(), buffer.readUtf(),
            buffer.readBoolean(), buffer.readLongArray(null, MAX_CHUNKS));
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
