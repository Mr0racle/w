package org.texboobcat.wcpu;

import com.mojang.logging.LogUtils;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

// Special rule "sable-plot-guard".
//
// A sub-level's blocks live in a "plot": chunks far outside the playable world that only Sable fills.
// A mod that asks the level about a block in the plot of a sub-level that does not exist (yet, any
// more, or because it used the sub-level's local position as a world position) makes the server
// GENERATE a chunk there, on the main thread, with world generation that was never meant to handle such
// coordinates. A report from a real server: create_submarine's sail system called Level.getFluidState
// for such a position and the server crashed inside the aquifer noise (index out of bounds).
//
// While the rule is on, a chunk request inside the plot grid whose sub-level chunk does not exist is
// answered with "no chunk" instead of generating one. The first time it happens the position and the
// calling code are written to the log so the mod that does it can be found.
public final class SablePlotGuard {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int TRACE_FRAMES = 14;

    private static final AtomicLong BLOCKED = new AtomicLong();
    private static volatile boolean broken;
    private static volatile boolean reported;

    private static MethodHandle container;
    private static MethodHandle inBounds;
    private static MethodHandle chunkAt;

    private SablePlotGuard() {
    }

    /** True if a chunk request at these chunk coordinates must not be allowed to generate a chunk. */
    public static boolean blocks(ServerLevel level, int chunkX, int chunkZ) {
        if (broken) {
            return false;
        }
        try {
            if (container == null && !link()) {
                return false;
            }
            Object found = container.invoke((Level) level);
            if (found == null || !(boolean) inBounds.invoke(found, chunkX, chunkZ)) {
                return false;
            }
            if (chunkAt.invoke(found, new ChunkPos(chunkX, chunkZ)) != null) {
                return false;
            }
            report(level, chunkX, chunkZ);
            return true;
        } catch (Throwable failure) {
            broken = true;
            LOGGER.warn("wcpu: sable-plot-guard could not query Sable and is now off", failure);
            return false;
        }
    }

    private static boolean link() throws ReflectiveOperationException {
        Class<?> type;
        try {
            type = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer", false,
                SablePlotGuard.class.getClassLoader());
        } catch (ClassNotFoundException absent) {
            broken = true;
            return false;
        }
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        inBounds = lookup.findVirtual(type, "inBounds", MethodType.methodType(boolean.class, int.class, int.class));
        chunkAt = lookup.findVirtual(type, "getChunk", MethodType.methodType(
            net.minecraft.world.level.chunk.LevelChunk.class, ChunkPos.class));
        container = lookup.findStatic(type, "getContainer", MethodType.methodType(type, Level.class));
        return true;
    }

    private static void report(ServerLevel level, int chunkX, int chunkZ) {
        BLOCKED.incrementAndGet();
        if (reported) {
            return;
        }
        reported = true;
        StringBuilder who = new StringBuilder();
        StackTraceElement[] stack = new Throwable().getStackTrace();
        for (int i = 1; i < stack.length && i <= TRACE_FRAMES; i++) {
            who.append("\n    at ").append(stack[i]);
        }
        LOGGER.warn("wcpu: sable-plot-guard refused to generate chunk [{}, {}] in {}: it is inside Sable's plot "
            + "grid but no sub-level owns it. Requested by:{}", chunkX, chunkZ,
            level.dimension().location(), who);
    }

    public static long blockedCount() {
        return BLOCKED.get();
    }
}
