package org.texboobcat.wcpu;

import com.mojang.logging.LogUtils;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.joml.Vector3dc;
import org.slf4j.Logger;
import org.texboobcat.wcpu.region.LevelRegionIndex;
import org.texboobcat.wcpu.region.Region;
import org.texboobcat.wcpu.region.RegionTracker;

// Special rule "sable-regions".
//
// Sable steps one physics scene for the whole dimension and has no way to slow one body. A sub-level
// belongs to the region it is in at the moment (by its position in the world), and a region that
// wcpu has slowed down (throttle ladder, /wcpu throttle set) advances at keep/divisor of normal
// speed. So the physics timestep of the dimension is scaled to the rate of the fastest region that
// has a sub-level in it: with every sub-level in a region at 1/4 the bodies move in smooth slow
// motion at a quarter of the speed. Skipping whole steps would save more but makes the motion
// jump once per divisor ticks. To save work the number of substeps is lowered with the rate (never
// below one), so a region at 1/2 or slower costs at least half the substeps. A sub-level outside every
// region (nobody near it) counts as full speed.
public final class SableRegionPhysics {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final AtomicLong SLOWED = new AtomicLong();
    private static volatile boolean broken;

    private static MethodHandle container;
    private static Method allSubLevels;
    private static Method logicalPose;
    private static Method position;
    private static Method getConfig;
    private static java.lang.reflect.Field substeps;
    private static Object activeConfig;
    private static int originalSubsteps;
    private static double scale = 1.0;

    private SableRegionPhysics() {
    }

    /**
     * Main thread, start of a tick's physics. Works out the pace of the regions the sub-levels are in and
     * sets the number of substeps for this tick to match, so a slowed region also costs fewer substeps.
     */
    public static void begin(ServerLevel level, Object physicsSystem) {
        restore();
        scale = 1.0;
        if (broken) {
            return;
        }
        try {
            LevelRegionIndex index = RegionTracker.index(level);
            List<?> subLevels = index == null ? null : subLevels(level);
            if (subLevels == null || subLevels.isEmpty()) {
                return;
            }
            double rate = fastestRate(index, subLevels);
            if (rate < 1.0) {
                scale = rate;
                reduceSubsteps(physicsSystem, rate);
                SLOWED.incrementAndGet();
            }
        } catch (Throwable failure) {
            broken = true;
            scale = 1.0;
            restore();
            LOGGER.warn("wcpu: sable-regions could not read Sable's physics and is now off", failure);
        }
    }

    /** End of the tick's physics: puts Sable's own substep count back. */
    public static void end() {
        restore();
        scale = 1.0;
    }

    /** How much of a normal tick of time the physics of this tick covers (1.0 = normal). */
    public static double timeScale() {
        return scale;
    }

    // Substeps follow the rate, so each one stays about as long as a normal one: at 1/2 of the speed
    // with 2 substeps there is 1 substep of the usual length; never fewer than one.
    private static void reduceSubsteps(Object physicsSystem, double rate) throws ReflectiveOperationException {
        if (getConfig == null) {
            getConfig = physicsSystem.getClass().getMethod("getConfig");
        }
        Object config = getConfig.invoke(physicsSystem);
        if (substeps == null) {
            substeps = config.getClass().getField("substepsPerTick");
        }
        int normal = substeps.getInt(config);
        int reduced = Math.max(1, Math.min(normal, (int) Math.round(normal * rate)));
        if (reduced != normal) {
            substeps.setInt(config, reduced);
            activeConfig = config;
            originalSubsteps = normal;
        }
    }

    private static void restore() {
        if (activeConfig != null) {
            try {
                substeps.setInt(activeConfig, originalSubsteps);
            } catch (IllegalAccessException impossible) {
                LOGGER.warn("wcpu: sable-regions could not restore Sable's substep count", impossible);
            }
            activeConfig = null;
        }
    }

    // The rate (1.0 = every tick) of the fastest region among those the sub-levels are in; a
    // sub-level in no region counts as full speed.
    private static double fastestRate(LevelRegionIndex index, List<?> subLevels) throws Throwable {
        double fastest = 0.0;
        for (Object subLevel : subLevels) {
            Vector3dc at = (Vector3dc) position.invoke(logicalPose.invoke(subLevel));
            Region region = index.regionForChunk(new ChunkPos(
                Math.floorDiv((int) Math.floor(at.x()), 16), Math.floorDiv((int) Math.floor(at.z()), 16)));
            double rate = region == null ? 1.0 : 1.0 / region.slowdown();
            fastest = Math.max(fastest, rate);
        }
        return fastest;
    }

    private static List<?> subLevels(ServerLevel level) throws Throwable {
        if (container == null) {
            Class<?> type = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer", false,
                SableRegionPhysics.class.getClassLoader());
            container = MethodHandles.publicLookup().findStatic(type, "getContainer",
                MethodType.methodType(type, net.minecraft.world.level.Level.class));
        }
        Object found = container.invoke((net.minecraft.world.level.Level) level);
        if (found == null) {
            return null;
        }
        if (allSubLevels == null) {
            allSubLevels = found.getClass().getMethod("getAllSubLevels");
        }
        List<?> all = (List<?>) allSubLevels.invoke(found);
        if (logicalPose == null && !all.isEmpty()) {
            logicalPose = all.get(0).getClass().getMethod("logicalPose");
            position = logicalPose.getReturnType().getMethod("position");
        }
        return all;
    }

    public static long slowedSteps() {
        return SLOWED.get();
    }
}
