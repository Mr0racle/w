package org.texboobcat.wcpu.client;

import dev.architectury.event.events.client.ClientGuiEvent;
import dev.architectury.networking.NetworkManager;
import net.minecraft.client.Minecraft;
import org.texboobcat.wcpu.network.MapTilesPayload;
import org.texboobcat.wcpu.network.RegionVisualizationPayload;

public final class WcpuClient {

    private static boolean initialized;

    private WcpuClient() {
    }

    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        NetworkManager.registerReceiver(NetworkManager.Side.S2C,
            RegionVisualizationPayload.TYPE, RegionVisualizationPayload.STREAM_CODEC,
            (payload, context) -> context.queue(() -> accept(payload)));
        NetworkManager.registerReceiver(NetworkManager.Side.S2C,
            MapTilesPayload.TYPE, MapTilesPayload.STREAM_CODEC,
            (payload, context) -> context.queue(() -> {
                if (Minecraft.getInstance().screen instanceof RegionMonitorScreen monitor) {
                    monitor.accept(payload);
                }
            }));
        ClientGuiEvent.RENDER_HUD.register((graphics, tickDelta) ->
            RegionOverlay.renderHud(graphics));
    }

    private static void accept(RegionVisualizationPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        if (payload.openMonitor()) {
            minecraft.setScreen(new RegionMonitorScreen(payload));
            return;
        }
        if (payload.monitor()) {
            if (minecraft.screen instanceof RegionMonitorScreen monitor) {
                monitor.accept(payload);
            }
            return;
        }
        if (minecraft.screen instanceof RegionMonitorScreen) {
            minecraft.setScreen(null);
        }
        RegionOverlay.accept(payload);
    }
}
