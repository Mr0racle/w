package org.texboobcat.wcpu;

import com.mojang.logging.LogUtils;
import dev.architectury.event.events.common.CommandRegistrationEvent;
import dev.architectury.event.events.common.LifecycleEvent;
import dev.architectury.event.events.common.TickEvent;
import dev.architectury.platform.Platform;
import dev.architectury.utils.Env;
import org.slf4j.Logger;
import org.texboobcat.wcpu.api.WcpuApiInternal;
import org.texboobcat.wcpu.command.WcpuCommand;
import org.texboobcat.wcpu.network.WcpuNetwork;
import org.texboobcat.wcpu.region.CompatibilityTicks;
import org.texboobcat.wcpu.region.ParallelNaturalSpawner;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.RegionPins;
import org.texboobcat.wcpu.region.RegionTracker;
import org.texboobcat.wcpu.region.RegionWorkers;

import java.util.TreeSet;

public final class Wcpu {

    public static final String MODID = "wcpu";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean initialized;

    private Wcpu() {
    }

    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        WcpuNetwork.registerRequestReceiver();

        if (Platform.getEnvironment() == Env.SERVER) {
            WcpuNetwork.registerServerPayload();
        }

        LifecycleEvent.SERVER_LEVEL_LOAD.register(serverLevel -> {
            RegionTracker.onLevelLoad(serverLevel);
            LOGGER.info("wcpu: tracking regions in {}", serverLevel.dimension().location());
        });
        LifecycleEvent.SERVER_LEVEL_UNLOAD.register(RegionTracker::onLevelUnload);

        TickEvent.SERVER_LEVEL_PRE.register(serverLevel -> {
            RegionTracker.onLevelTick(serverLevel);
            LevelRegionIndex index = RegionTracker.index(serverLevel);
            if (index != null) {
                RegionPins.of(serverLevel).apply(index);
            }
            WcpuCommand.tickVisualization(serverLevel);
        });

        LifecycleEvent.SERVER_STARTED.register(server -> {
            CompatibilityReporter.setServer(server);
            applyRemoteCompatibilityRules();
        });

        LifecycleEvent.SERVER_STOPPED.register(server -> {
            CompatibilityReporter.setServer(null);
            RegionWorkers.stop();
            RegionTracker.reset();
            WcpuApiInternal.configureRemoteMainThreadEntities(java.util.List.of());
            WcpuApiInternal.configureRemoteMainThreadBlockEntities(java.util.List.of());
            CompatibilityTicks.configureRemoteEntitySerialization(false);
        });

        CommandRegistrationEvent.EVENT.register((dispatcher, registry, selection) ->
            WcpuCommand.register(dispatcher));
    }

    private static void applyRemoteCompatibilityRules() {
        var remoteRules = CompatibilityReporter.loadRemoteRules();
        WcpuApiInternal.configureRemoteMainThreadEntities(
            withBuiltInRules(remoteRules.mainThreadEntities()));
        WcpuApiInternal.configureRemoteMainThreadBlockEntities(withBuiltInBlockEntityRules(
            remoteRules.mainThreadBlockEntities()));
        CompatibilityTicks.configureRemoteEntitySerialization(
            !remoteRules.serializeEntityTickMods().isEmpty());
        if (!remoteRules.mainThreadEntities().isEmpty()) {
            LOGGER.info("wcpu: applying {} remote main-thread entity exclusion(s): {}",
                remoteRules.mainThreadEntities().size(),
                String.join(", ", remoteRules.mainThreadEntities()));
        }
        if (!remoteRules.mainThreadBlockEntities().isEmpty()) {
            LOGGER.info("wcpu: applying {} remote main-thread block-entity exclusion(s): {}",
                remoteRules.mainThreadBlockEntities().size(),
                String.join(", ", remoteRules.mainThreadBlockEntities()));
        }
        if (!remoteRules.serializeEntityTickMods().isEmpty()) {
            LOGGER.info("wcpu: serializing entity ticks for loaded mod(s): {}",
                String.join(", ", remoteRules.serializeEntityTickMods()));
        }
        if (!remoteRules.serialNaturalSpawningMods().isEmpty()) {
            ParallelNaturalSpawner.forceSerial("remote compatibility override for loaded mod(s): "
                + String.join(", ", remoteRules.serialNaturalSpawningMods()));
            LOGGER.info("wcpu: using serial natural spawning for loaded mod(s): {}",
                String.join(", ", remoteRules.serialNaturalSpawningMods()));
        }
        if (Config.regionsEnabled && Config.parallelTickingConfigured()) {
            applySerialRegionRules(remoteRules);
        }
    }

    // Rules shipped with the mod apply whether or not the remote rules could be fetched.
    private static java.util.List<String> withBuiltInRules(java.util.List<String> remote) {
        java.util.List<String> builtIn = BuiltInCompatibility.mainThreadEntities(
            dev.architectury.platform.Platform::isModLoaded);
        if (!builtIn.isEmpty()) {
            LOGGER.info("wcpu: built-in compatibility, main-thread entities: {}",
                String.join(", ", builtIn));
        }
        java.util.List<String> all = new java.util.ArrayList<>(remote);
        all.addAll(builtIn);
        return all;
    }

    private static java.util.List<String> withBuiltInBlockEntityRules(java.util.List<String> remote) {
        java.util.List<String> builtIn = BuiltInCompatibility.mainThreadBlockEntities(
            dev.architectury.platform.Platform::isModLoaded);
        if (!builtIn.isEmpty()) {
            LOGGER.info("wcpu: built-in compatibility, main-thread block entities: {}",
                String.join(", ", builtIn));
        }
        java.util.List<String> all = new java.util.ArrayList<>(remote);
        all.addAll(builtIn);
        return all;
    }

    private static void applySerialRegionRules(CompatibilityReporter.RemoteRules remoteRules) {
        var forcedSerialMods = new TreeSet<>(CompatibilityReporter.loadedForcedSerialMods());
        forcedSerialMods.addAll(remoteRules.serialRegionMods());
        if (forcedSerialMods.isEmpty()) {
            RegionWorkers.start();
            LOGGER.info("wcpu: independent region ticking enabled; the server will fall "
                + "back to serial ticking for this session on the first unsafe access.");
        } else {
            RegionTracker.forceSerial("configured compatibility override for loaded mod(s): "
                + String.join(", ", forcedSerialMods));
        }
    }
}
