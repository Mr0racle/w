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
// jump once per divisor ticks. A sub-level outside every region (nobody near it) counts as full speed.
public final class SableRegionPhysics {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final AtomicLong SLOWED = new AtomicLong();
    private static volatile boolean broken;

    private static MethodHandle container;
    private static Method allSubLevels;
    private static Method logicalPose;
    private static Method position;

    private SableRegionPhysics() {
    }

    /**
     * Main thread, once per physics substep. How fast time runs for the physics of this dimension, 1.0
     * for normal speed: the rate of the fastest region that has a sub-level in it.
     */
    public static double timeScale(ServerLevel level) {
        if (broken) {
            return 1.0;
        }
        try {
            LevelRegionIndex index = RegionTracker.index(level);
            List<?> subLevels = index == null ? null : subLevels(level);
            if (subLevels == null || subLevels.isEmpty()) {
                return 1.0;
            }
            double scale = fastestRate(index, subLevels);
            if (scale < 1.0) {
                SLOWED.incrementAndGet();
            }
            return scale;
        } catch (Throwable failure) {
            broken = true;
            LOGGER.warn("wcpu: sable-regions could not read Sable's sub-levels and is now off", failure);
            return 1.0;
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
