package org.texboobcat.wcpu.region;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.texboobcat.wcpu.Config;
import org.texboobcat.wcpu.api.WcpuApi;

import javax.annotation.Nullable;
import java.util.function.Consumer;

/** Internal routing for whole-tick compatibility fallbacks. */
public final class CompatibilityTicks {

    private static final Object ENTITY_TICK_LOCK = new Object();
    private static volatile boolean remoteEntitySerialization;

    private CompatibilityTicks() {
    }

    public static void tickEntity(Entity entity, Consumer<Entity> consumer) {
        Runnable tick = () -> runEntityTick(() -> {
            try {
                consumer.accept(entity);
            } catch (RuntimeException | Error failure) {
                if (RegionWorkers.isWorkerThread()) {
                    String entityTypeId = BuiltInRegistries.ENTITY_TYPE.getKey(
                        entity.getType()).toString();
                    throw entityTickFailure(entityTypeId, failure);
                }
                throw failure;
            }
        });
        if (!deferSubLevelEntity(entity, tick) && !deferEntity(entity.getType(), tick)) {
            tick.run();
        }
    }

    static RuntimeException entityTickFailure(String entityTypeId, Throwable failure) {
        return new TickFailure(entityTypeId, null, failure);
    }

    static RuntimeException blockEntityTickFailure(String blockEntityTypeId, Throwable failure) {
        return new TickFailure(null, blockEntityTypeId, failure);
    }

    @Nullable
    public static String failedEntityTypeId(@Nullable Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof TickFailure tickFailure) {
                return tickFailure.entityTypeId;
            }
        }
        return null;
    }

    @Nullable
    public static String failedBlockEntityTypeId(@Nullable Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof TickFailure tickFailure) {
                return tickFailure.blockEntityTypeId;
            }
        }
        return null;
    }

    public static void configureRemoteEntitySerialization(boolean enabled) {
        remoteEntitySerialization = enabled;
    }

    static void runEntityTick(Runnable tick) {
        if (!Config.serializeEntityTicks && !remoteEntitySerialization) {
            tick.run();
            return;
        }
        // A single lock is intentionally global because compatibility state may be shared by
        // unrelated entity types and regions.
        synchronized (ENTITY_TICK_LOCK) {
            tick.run();
        }
    }

    // Sable updates sub-level poses on the main thread, so an entity bound to one must not be
    // ticked by a worker at the same time.
    private static boolean deferSubLevelEntity(Entity entity, Runnable tick) {
        if (!RegionWorkers.isWorkerThread() || !org.texboobcat.wcpu.SableTracking.isBoundToSubLevel(entity)) {
            return false;
        }
        DeferredMainThreadWork.deferGlobal(MainThreadBoundaries.Boundary.MOD_COMPATIBILITY, tick);
        return true;
    }

    static boolean deferEntity(EntityType<?> type, Runnable tick) {
        if (!WcpuApi.requiresMainThreadEntityTick(type)
            || !RegionWorkers.isWorkerThread()) {
            return false;
        }
        DeferredMainThreadWork.deferGlobal(MainThreadBoundaries.Boundary.MOD_COMPATIBILITY, tick);
        return true;
    }

    public static boolean deferBlockEntity(BlockEntityType<?> type, Runnable tick) {
        if (!WcpuApi.requiresMainThreadBlockEntityTick(type)
            || !RegionWorkers.isWorkerThread()) {
            return false;
        }
        DeferredMainThreadWork.deferGlobal(MainThreadBoundaries.Boundary.MOD_COMPATIBILITY, tick);
        return true;
    }

    private static final ThreadLocal<Boolean> IN_BLOCK_ENTITY_TICK = ThreadLocal.withInitial(() -> false);

    public static boolean inBlockEntityTick() {
        return IN_BLOCK_ENTITY_TICK.get();
    }

    public static void tickBlockEntity(BlockEntityType<?> type, Runnable tick) {
        IN_BLOCK_ENTITY_TICK.set(true);
        try {
            tick.run();
        } catch (RuntimeException | Error failure) {
            handleBlockEntityFailure(type, tick, failure);
        } finally {
            IN_BLOCK_ENTITY_TICK.set(false);
        }
    }

    private static void handleBlockEntityFailure(BlockEntityType<?> type, Runnable tick,
                                                 Throwable failure) {
        String typeId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type).toString();
        if (RegionWorkers.isWorkerThread() && MainThreadRetry.causedBy(failure)) {
            // Learned per type: from now on this block entity type ticks on the main thread.
            if (LEARNED.add(type)) {
                org.slf4j.LoggerFactory.getLogger(CompatibilityTicks.class).info(
                    "wcpu: {} reads chunks that are not loaded; ticking it on the main thread", typeId);
            }
            WcpuApi.registerMainThreadBlockEntity(type);
            DeferredMainThreadWork.deferGlobal(MainThreadBoundaries.Boundary.MOD_COMPATIBILITY, tick);
            return;
        }
        if (RegionWorkers.isWorkerThread()) {
            throw blockEntityTickFailure(typeId, failure);
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw (RuntimeException) failure;
    }

    private static final java.util.Set<BlockEntityType<?>> LEARNED =
        java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final class TickFailure extends RuntimeException {

        @Nullable private final String entityTypeId;
        @Nullable private final String blockEntityTypeId;

        private TickFailure(@Nullable String entityTypeId, @Nullable String blockEntityTypeId,
                            Throwable cause) {
            super("tick failed for " + (entityTypeId == null ? blockEntityTypeId : entityTypeId),
                cause);
            this.entityTypeId = entityTypeId;
            this.blockEntityTypeId = blockEntityTypeId;
        }
    }
}
