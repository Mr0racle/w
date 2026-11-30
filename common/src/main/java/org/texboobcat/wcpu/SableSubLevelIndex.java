package org.texboobcat.wcpu;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;

// Special rule "sable-index".
//
// Every entity move, in-block check, fluid push and collision asks Sable which sub-levels intersect
// a box, and Sable answers by testing the box against EVERY sub-level of the dimension. With hundreds
// of small sub-levels (debris after a fight) that scan is repeated for every entity several times a
// tick. A profile of the real server showed it as the second biggest Sable cost after the physics step.
//
// This keeps a grid of 16x16 block columns: after the container's tick (physics has just moved
// everything) each sub-level is entered into the columns its bounding box touches, and a query only
// looks at the columns of its own box. Candidates are still tested against the live bounding box,
// so the answer is the same as the full scan. If anything about the grid is not trustworthy (the
// number of sub-levels changed since it was built, a huge box) the caller uses the full scan.
public final class SableSubLevelIndex {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final int CELL_SHIFT = 4;
    private static final int MARGIN = 2;
    private static final int MAX_CELLS = 4096;
    /** Below this many sub-levels the plain scan is cheaper than the grid. */
    private static final int MIN_SUB_LEVELS = 12;

    private static volatile boolean broken;
    private static Method boundingBox;
    private static Method minX;
    private static Method minZ;
    private static Method maxX;
    private static Method maxZ;
    private static Method intersects;

    private final Map<Long, List<Object>> cells = new HashMap<>();
    private final List<Object> oversized = new ArrayList<>();
    private final int count;

    private SableSubLevelIndex(int count) {
        this.count = count;
    }

    /** Main thread, after the container ticked: the grid for the current sub-levels, or null if none is worth it. */
    public static SableSubLevelIndex build(List<?> subLevels) {
        if (broken || subLevels.size() < MIN_SUB_LEVELS) {
            return null;
        }
        try {
            resolve(subLevels.get(0));
            SableSubLevelIndex index = new SableSubLevelIndex(subLevels.size());
            for (Object subLevel : subLevels) {
                index.insert(subLevel);
            }
            return index;
        } catch (Throwable failure) {
            broken = true;
            LOGGER.warn("wcpu: sable-index could not read Sable's sub-levels and is now off", failure);
            return null;
        }
    }

    private static void resolve(Object sample) throws ReflectiveOperationException {
        if (boundingBox != null) {
            return;
        }
        Method box = sample.getClass().getMethod("boundingBox");
        Class<?> type = box.getReturnType();
        minX = type.getMethod("minX");
        minZ = type.getMethod("minZ");
        maxX = type.getMethod("maxX");
        maxZ = type.getMethod("maxZ");
        intersects = type.getMethod("intersects", type);
        boundingBox = box;
    }

    private static int cell(double coordinate, int margin) {
        return (int) Math.floor(coordinate + margin) >> CELL_SHIFT;
    }

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
    }

    private void insert(Object subLevel) throws ReflectiveOperationException {
        Object box = boundingBox.invoke(subLevel);
        int x0 = cell((double) minX.invoke(box), -MARGIN);
        int x1 = cell((double) maxX.invoke(box), MARGIN);
        int z0 = cell((double) minZ.invoke(box), -MARGIN);
        int z1 = cell((double) maxZ.invoke(box), MARGIN);
        if ((long) (x1 - x0 + 1) * (z1 - z0 + 1) > MAX_CELLS) {
            this.oversized.add(subLevel);
            return;
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                this.cells.computeIfAbsent(key(x, z), ignored -> new ArrayList<>(2)).add(subLevel);
            }
        }
    }

    /**
     * The sub-levels whose live bounding box intersects the query, or null when the full scan should be
     * used. {@code liveCount} is the container's current number of sub-levels.
     */
    public List<Object> query(Object bounds, int liveCount) {
        if (broken || liveCount != this.count) {
            return null;
        }
        try {
            return collect(bounds);
        } catch (Throwable failure) {
            broken = true;
            LOGGER.warn("wcpu: sable-index could not query Sable's sub-levels and is now off", failure);
            return null;
        }
    }

    private List<Object> collect(Object bounds) throws ReflectiveOperationException {
        int x0 = cell((double) minX.invoke(bounds), -MARGIN);
        int x1 = cell((double) maxX.invoke(bounds), MARGIN);
        int z0 = cell((double) minZ.invoke(bounds), -MARGIN);
        int z1 = cell((double) maxZ.invoke(bounds), MARGIN);
        if ((long) (x1 - x0 + 1) * (z1 - z0 + 1) > MAX_CELLS) {
            return null;
        }
        List<Object> found = new ArrayList<>(4);
        for (Object subLevel : this.oversized) {
            addIfIntersecting(found, subLevel, bounds);
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                addCell(found, this.cells.get(key(x, z)), bounds);
            }
        }
        return found;
    }

    private static void addCell(List<Object> found, List<Object> inCell, Object bounds)
        throws ReflectiveOperationException {
        if (inCell == null) {
            return;
        }
        for (Object subLevel : inCell) {
            addIfIntersecting(found, subLevel, bounds);
        }
    }

    private static void addIfIntersecting(List<Object> found, Object subLevel, Object bounds)
        throws ReflectiveOperationException {
        for (Object known : found) {
            if (known == subLevel) {
                return;
            }
        }
        if ((boolean) intersects.invoke(boundingBox.invoke(subLevel), bounds)) {
            found.add(subLevel);
        }
    }
}
