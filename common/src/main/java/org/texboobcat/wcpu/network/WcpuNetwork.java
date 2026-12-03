package org.texboobcat.wcpu.network;

import dev.architectury.networking.NetworkManager;
import net.minecraft.server.level.ServerPlayer;
import org.texboobcat.wcpu.command.RegionMonitor;

public final class WcpuNetwork {

    private WcpuNetwork() {
    }

    public static void registerServerPayload() {
        NetworkManager.registerS2CPayloadType(
            RegionVisualizationPayload.TYPE, RegionVisualizationPayload.STREAM_CODEC);
        NetworkManager.registerS2CPayloadType(MapTilesPayload.TYPE, MapTilesPayload.STREAM_CODEC);
    }

    // The client-to-server receiver is needed on both sides, unlike the types above.
    public static void registerRequestReceiver() {
        NetworkManager.registerReceiver(NetworkManager.Side.C2S,
            MonitorRequestPayload.TYPE, MonitorRequestPayload.STREAM_CODEC,
            (payload, context) -> context.queue(() -> {
                if (context.getPlayer() instanceof ServerPlayer player) {
                    RegionMonitor.handle(player, payload);
                }
            }));
    }
}
