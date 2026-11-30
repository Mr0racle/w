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
// speed. The physics of the dimension follows the fastest region that has a sub-level in it: the
// number of substeps of a tick is lowered with that rate (never below one). Sable divides the tick by
// the number of substeps, so each substep gets longer and the bodies keep their real speed and move
// smoothly; only the steps are coarser. Skipping whole steps would save more but makes the motion
// jump once per divisor ticks. A sub-level outside every region (nobody near it) counts as full speed.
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

    private SableRegionPhysics() {
    }

    /**
     * Main thread, start of a tick's physics. Works out the pace of the regions the sub-levels are in and
     * sets the number of substeps for this tick to match, so a slowed region also costs fewer substeps.
     */
    public static void begin(ServerLevel level, Object physicsSystem) {
        restore();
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
                reduceSubsteps(physicsSystem, rate);
                SLOWED.incrementAndGet();
            }
        } catch (Throwable failure) {
            broken = true;
                restore();
            LOGGER.warn("wcpu: sable-regions could not read Sable's physics and is now off", failure);
        }
    }

    /** End of the tick's physics: puts Sable's own substep count back. */
    public static void end() {
        restore();
    }

    // Substeps follow the rate: with 2 substeps a region at 1/2 or slower gets 1, never fewer than one.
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
