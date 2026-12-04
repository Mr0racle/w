package org.texboobcat.wcpu;

import dev.architectury.networking.NetworkManager;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import org.texboobcat.wcpu.client.WcpuClient;
import org.texboobcat.wcpu.network.MonitorRequestPayload;

@Mod(value = Wcpu.MODID, dist = Dist.CLIENT)
public final class Wcpu {

    public static final String MODID = "wcpu";

    public Wcpu() {
        // Sending the map's requests needs the type registered. The full mod on the server
        // answers them; here nothing does, including on a single-player world.
        NetworkManager.registerReceiver(NetworkManager.Side.C2S,
            MonitorRequestPayload.TYPE, MonitorRequestPayload.STREAM_CODEC,
            (payload, context) -> { });
        WcpuClient.init();
    }
}
