package org.texboobcat.wcpu.region;

import java.util.concurrent.atomic.LongAdder;

// Counters for the seam between the two halves of a cut region. They are what turns a quiet bug at
// the seam into a number: a bad cut shows up as many deferred writes and skipped reads.
//
// Written from workers, read from commands, so every counter is a LongAdder. Contains no Minecraft
// types.
public final class SplitStats {

    private static final LongAdder CUTS = new LongAdder();
    private static final LongAdder UNCUTS = new LongAdder();
    private static final LongAdder DEFERRED_WRITES = new LongAdder();
    private static final LongAdder SKIPPED_ENTITY_READS = new LongAdder();
    private static final LongAdder REFUSED_BLOCK_ENTITIES = new LongAdder();
    private static final LongAdder SELF_CHECK_FAILURES = new LongAdder();
    private static volatile String lastCut = "none";

    private SplitStats() {
    }

    public static void cut(CutLine line) {
        CUTS.increment();
        lastCut = line.toString();
    }

    public static void uncut() {
        UNCUTS.increment();
    }

    /** A worker's write that landed in the sibling half and was handed to the main thread. */
    public static void deferredWrite() {
        DEFERRED_WRITES.increment();
    }

    /** An entity query that skipped a sibling cell because its worker was running. */
    public static void skippedEntityRead() {
        SKIPPED_ENTITY_READS.increment();
    }

    /** A block entity reported as absent because the sibling was ticking its block entities. */
    public static void refusedBlockEntity() {
        REFUSED_BLOCK_ENTITIES.increment();
    }

    public static void selfCheckFailed() {
        SELF_CHECK_FAILURES.increment();
    }

    public static long cuts() {
        return CUTS.sum();
    }

    public static long uncuts() {
        return UNCUTS.sum();
    }

    public static long deferredWrites() {
        return DEFERRED_WRITES.sum();
    }

    public static long skippedEntityReads() {
        return SKIPPED_ENTITY_READS.sum();
    }

    public static long refusedBlockEntities() {
        return REFUSED_BLOCK_ENTITIES.sum();
    }

    public static long selfCheckFailures() {
        return SELF_CHECK_FAILURES.sum();
    }

    public static String lastCut() {
        return lastCut;
    }

    // Everything that crossed the seam: the figure a cut is judged by.
    public static long crossings() {
        return deferredWrites() + skippedEntityReads() + refusedBlockEntities();
    }
}
