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
// Sable steps one physics scene for the whole dimension and has no way to pause one body. A sub-level
// belongs to the region it is in at the moment (by its position in the world), and a region that
// wcpu has slowed down (throttle ladder, /wcpu throttle set) runs only some of its ticks. So the
// physics step is skipped on a tick when every sub-level of the dimension is in a region that is
// not running on that tick. As soon as one sub-level is in a region that runs, the step happens
// as usual. A sub-level outside every region (nobody near it) counts as running.
//
// Skipped steps make the bodies move slower in real time, the same way throttled entities do.
public final class SableRegionPhysics {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final AtomicLong SKIPPED = new AtomicLong();
    private static volatile boolean broken;

    private static MethodHandle container;
    private static Method allSubLevels;
    private static Method logicalPose;
    private static Method position;

    private SableRegionPhysics() {
    }

    /** Main thread, start of the level's physics step. True when this step must be skipped. */
    public static boolean skipStep(ServerLevel level) {
        if (broken) {
            return false;
        }
        try {
            LevelRegionIndex index = RegionTracker.index(level);
            List<?> subLevels = index == null ? null : subLevels(level);
            if (subLevels == null || subLevels.isEmpty() || anyRuns(index, subLevels)) {
                return false;
            }
            SKIPPED.incrementAndGet();
            return true;
        } catch (Throwable failure) {
            broken = true;
            LOGGER.warn("wcpu: sable-regions could not read Sable's sub-levels and is now off", failure);
            return false;
        }
    }

    // True if some sub-level is in a region that runs on this tick, or in no region at all.
    private static boolean anyRuns(LevelRegionIndex index, List<?> subLevels) throws Throwable {
        long tick = index.serverTick();
        for (Object subLevel : subLevels) {
            Vector3dc at = (Vector3dc) position.invoke(logicalPose.invoke(subLevel));
            Region region = index.regionForChunk(new ChunkPos(
                Math.floorDiv((int) Math.floor(at.x()), 16), Math.floorDiv((int) Math.floor(at.z()), 16)));
            if (region == null) {
                return true;
            }
            int slice = region.sliceOn(tick);
            if (slice < 0 || slice < region.keep()) {
                return true;
            }
        }
        return false;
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

    public static long skippedSteps() {
        return SKIPPED.get();
    }
}
