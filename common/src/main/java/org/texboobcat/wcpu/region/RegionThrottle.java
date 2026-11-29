package org.texboobcat.wcpu.region;

import org.texboobcat.wcpu.Config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

// Steps the most expensive region down the rate ladder (20, 15, 10, 6.7, 5, 4, 2.5, 2, 1.25 TPS)
// until projected work fits the tick budget.
// Parallel projection uses max(largest region, total work / worker lanes); serial uses total work.
// Regions below minThrottleMillis remain unthrottled to avoid reacting to measurement noise.
//
// A region whose whole-tick cost reaches EXTREME_NANOS is dropped to the last rung (1 TPS)
// regardless of the budget, so that one runaway area cannot hold the server hostage. It is
// released only once its cost falls below half the threshold, so it does not flap.
public final class RegionThrottle {

    static final long EXTREME_NANOS = 100_000_000L;

    private RegionThrottle() {
    }

    // Assigns a divisor to every region. Main thread, once per level tick, before any subsystem
    // runs so that all three see the same decision.
    //
    // Reads configuration and delegates. The policy itself takes its inputs as arguments so it
    // can be tested without a running game: Config builds a ModConfigSpec in its
    // static initializer and cannot even be loaded outside NeoForge.
    public static void apply(Collection<Region> regions) {
        apply(regions,
            Config.adaptiveThrottling,
            effectiveBudgetNanos(
                RegionTracker.serverTickNanos(),
                RegionTracker.regionWorkNanos(),
                (long) (Config.targetTickMillis * 1_000_000.0),
                (long) (Config.regionBudgetMillis * 1_000_000.0)),
            (long) (Config.minThrottleMillis * 1_000_000.0),
            Config.maxTickDivisor,
            parallelLanes(regions.size()),
            (long) (Config.laneBudgetMillis * 1_000_000.0));
    }

    // How much of a tick region work may take.
    //
    // Derived from what the server is actually doing rather than fixed, because a fixed budget
    // throttles by the wrong criterion. With a 25 ms budget the throttle engaged whenever region
    // work passed 25 ms, even on a server holding a comfortable 20 TPS at 41 ms per tick, where it
    // halved a busy area's tick rate and bought nothing. Measured against no mod at all, that was a
    // regression rather than an improvement.
    //
    // What matters is the tick as a whole. The chunk system, networking, and block entities
    // outside regions are overhead the regions cannot control,
    // so the budget is whatever is left of the target after paying it. On a healthy server the
    // remainder is large and nothing is throttled; as overhead or region cost grows, the budget
    // tightens and the throttle engages when the tick is at risk.
    //
    // serverTickNanos: measured tick time, smoothed by the server
    // regionWorkNanos: what regions cost inside that tick
    // targetNanos: the tick time to steer toward, under the 50 ms limit
    // floorNanos: regions are never squeezed below this, however large the overhead
    static long effectiveBudgetNanos(long serverTickNanos, long regionWorkNanos, long targetNanos,
                                     long floorNanos) {
        // Before any tick has been measured, fall back to the floor rather than inventing headroom.
        if (serverTickNanos <= 0L) {
            return floorNanos;
        }
        long overhead = Math.max(0L, serverTickNanos - regionWorkNanos);
        return Math.max(floorNanos, targetNanos - overhead);
    }

    // The policy without the per-worker limit.
    static void apply(Collection<Region> regions, boolean adaptive, long budgetNanos,
                      long floorNanos, int maxDivisor, int lanes) {
        apply(regions, adaptive, budgetNanos, floorNanos, maxDivisor, lanes, Long.MAX_VALUE);
    }

    // The policy, with every input explicit. laneNanos is the most region work one worker may
    // carry per tick, judged on the slowly averaged cost. A rate an admin pinned with
    // /wcpu throttle wins over everything above, whether or not adaptive throttling is on.
    static void apply(Collection<Region> regions, boolean adaptive, long budgetNanos,
                      long floorNanos, int maxDivisor, int lanes, long laneNanos) {
        applyAdaptive(regions, adaptive, budgetNanos, floorNanos, maxDivisor, lanes, laneNanos);
        for (Region region : regions) {
            if (region.forcedRung() >= 0) {
                setRung(region, region.forcedRung());
                region.setRelax(-1, 0);
            }
        }
    }

    private static void applyAdaptive(Collection<Region> regions, boolean adaptive, long budgetNanos,
                                      long floorNanos, int maxDivisor, int lanes, long laneNanos) {
        if (!adaptive) {
            for (Region region : regions) {
                region.setTickDivisor(1);
                region.setRelax(-1, 0);
            }
            return;
        }

        List<Region> all = new ArrayList<>(regions);
        int[] previous = new int[all.size()];
        for (int i = 0; i < previous.length; i++) {
            previous[i] = rungOf(all.get(i));
        }
        List<Region> candidates = resetAndFindCandidates(all, previous, floorNanos);

        long projected = projectedTickNanos(all, lanes);
        if (projected > budgetNanos && !candidates.isEmpty()) {
            // Most expensive contributor first; re-sorted each pass because stepping changes the order.
            candidates.sort(Comparator.comparingLong(RegionThrottle::contribution).reversed());
            throttle(all, candidates, projected, budgetNanos, maxRung(maxDivisor), lanes);
        }
        enforceLaneBudget(all, floorNanos, maxRung(maxDivisor), lanes, laneNanos);
        relax(all, previous);
    }

    // Per-worker limit. The overall budget follows how the server is doing, so on a healthy server a
    // single 40 ms region fits it and is never slowed even though its worker is busy for most of the
    // tick. This pass holds the work one worker carries (the largest region, or the total spread
    // over the workers) under laneNanos. It reads the slowly averaged cost so that a short spike
    // does not move a region to another rate.
    private static void enforceLaneBudget(List<Region> all, long floorNanos, int maxRung, int lanes,
                                          long laneNanos) {
        if (laneNanos == Long.MAX_VALUE) {
            return;
        }
        long projected = laneProjection(all, lanes);
        while (projected > laneNanos) {
            Region worst = worstThrottlable(all, floorNanos, maxRung);
            if (worst == null) {
                return;
            }
            setRung(worst, rungOf(worst) + 1);
            projected = laneProjection(all, lanes);
        }
    }

    // The region adding the most to a worker's load that can still be slowed one more rung.
    private static Region worstThrottlable(List<Region> all, long floorNanos, int maxRung) {
        Region worst = null;
        long worstShare = 0L;
        for (Region region : all) {
            int rung = rungOf(region);
            long share = slowContribution(region);
            boolean canStep = rung < EXTREME_RUNG && rung < maxRung;
            if (canStep && region.slowCostNanos() > floorNanos && share > worstShare) {
                worst = region;
                worstShare = share;
            }
        }
        return worst;
    }

    private static long slowContribution(Region region) {
        return (long) (region.slowCostNanos() / region.slowdown());
    }

    // The work the busiest worker carries: the larger of the biggest region and the even share.
    static long laneProjection(List<Region> regions, int lanes) {
        long sum = 0L;
        long largest = 0L;
        for (Region region : regions) {
            long share = slowContribution(region);
            sum += share;
            largest = Math.max(largest, share);
        }
        return lanes <= 1 ? sum : Math.max(largest, sum / lanes);
    }

    // ---- the ladder ------------------------------------------------------------------------
    //
    // A region runs keep of every divisor member slices per tick, so each rung is a rate of
    // keep/divisor: 20, 15, 10, 6.7, 5, 4, 2.5, 2, 1.25 and 1 TPS. The last rung is only used by the
    // extreme rule.
    private static final int[] RUNG_KEEP = {1, 3, 1, 1, 1, 1, 1, 1, 1, 1};
    private static final int[] RUNG_DIVISOR = {1, 4, 2, 3, 4, 5, 8, 10, 16, 20};

    static final int EXTREME_RUNG = RUNG_DIVISOR.length - 1;
    // A region steps back toward full speed only when its cost at the faster rate stays below this
    // (the 50 ms tick) for RELAX_STABLE_TICKS in a row, so a region that cannot actually keep up at
    // the faster rate is never let back in just because the estimate dipped for a moment.
    static final long RELAX_LIMIT_NANOS = 50_000_000L;
    static final int RELAX_STABLE_TICKS = 40;

    // The rates an admin can pin a region to: "1/1" is full speed, then 3/4, 1/2 ... 1/20.
    public static List<String> rungLabels() {
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < RUNG_DIVISOR.length; i++) {
            labels.add(RUNG_KEEP[i] + "/" + RUNG_DIVISOR[i]);
        }
        return labels;
    }

    // The rung for a label from rungLabels(), or -1.
    public static int parseRung(String label) {
        return rungLabels().indexOf(label);
    }

    static int rungOf(Region region) {
        int divisor = region.tickDivisor();
        int keep = region.keep();
        for (int i = 0; i < RUNG_DIVISOR.length; i++) {
            if (RUNG_DIVISOR[i] == divisor && RUNG_KEEP[i] == keep) {
                return i;
            }
        }
        // Not a ladder rate (set by hand): the first rung that is at least as slow.
        for (int i = 0; i < RUNG_DIVISOR.length; i++) {
            if ((double) RUNG_DIVISOR[i] / RUNG_KEEP[i] >= region.slowdown()) {
                return i;
            }
        }
        return EXTREME_RUNG;
    }

    private static void setRung(Region region, int rung) {
        region.setRate(RUNG_KEEP[rung], RUNG_DIVISOR[rung]);
    }

    // Cost of a full tick of this region if it ran at this rung.
    private static long costAt(Region region, int rung) {
        return region.costNanos() * RUNG_KEEP[rung] / RUNG_DIVISOR[rung];
    }

    // The slowest rung ordinary throttling may use, from regions.maxTickDivisor.
    static int maxRung(int maxDivisor) {
        int rung = 0;
        for (int i = 1; i < EXTREME_RUNG; i++) {
            if ((double) RUNG_DIVISOR[i] / RUNG_KEEP[i] <= maxDivisor) {
                rung = i;
            }
        }
        return rung;
    }

    private static List<Region> resetAndFindCandidates(List<Region> regions, int[] previous,
                                                         long floorNanos) {
        List<Region> candidates = new ArrayList<>(regions.size());
        for (int i = 0; i < regions.size(); i++) {
            Region region = regions.get(i);
            boolean wasExtreme = previous[i] == EXTREME_RUNG;
            setRung(region, 0);
            long cost = region.costNanos();
            if (cost >= (wasExtreme ? EXTREME_NANOS / 2 : EXTREME_NANOS)) {
                setRung(region, EXTREME_RUNG);
            } else if (cost > floorNanos) {
                candidates.add(region);
            }
        }
        return candidates;
    }

    private static void throttle(List<Region> all, List<Region> candidates, long projected,
                                 long budgetNanos, int maxRung, int lanes) {
        while (projected > budgetNanos && !candidates.isEmpty()) {
            Region worst = candidates.get(0);
            int rung = rungOf(worst);
            if (rung >= maxRung) {
                candidates.remove(0);
                continue;
            }

            setRung(worst, rung + 1);
            // Recomputed rather than adjusted: under a makespan estimate, slowing one region
            // does not reduce the projection by that amount when a different region is now
            // the tallest lane.
            projected = projectedTickNanos(all, lanes);

            candidates.sort(Comparator.comparingLong(RegionThrottle::contribution).reversed());
        }
    }

    // Stepping back toward full speed is slower than stepping away from it. A region that was
    // throttled last tick and would now run faster moves only to the fastest rung whose cost is
    // under the 50 ms tick, and only after that has held for RELAX_STABLE_TICKS. Until then it
    // keeps its previous rate; if no faster rung fits, it keeps being slowed.
    private static void relax(List<Region> all, int[] previous) {
        for (int i = 0; i < previous.length; i++) {
            Region region = all.get(i);
            int wanted = rungOf(region);
            if (wanted >= previous[i]) {
                region.setRelax(-1, 0);
                continue;
            }
            int target = fastestStableRung(region, wanted, previous[i]);
            if (target < 0) {
                region.setRelax(-1, 0);
                setRung(region, previous[i]);
                continue;
            }
            int streak = region.relaxTarget() == target ? region.relaxStreak() + 1 : 1;
            if (streak >= RELAX_STABLE_TICKS) {
                setRung(region, target);
                region.setRelax(-1, 0);
            } else {
                setRung(region, previous[i]);
                region.setRelax(target, streak);
            }
        }
    }

    // The fastest rung in [wanted, previous) that fits under the tick limit, or -1.
    private static int fastestStableRung(Region region, int wanted, int previous) {
        for (int rung = wanted; rung < previous; rung++) {
            if (costAt(region, rung) < RELAX_LIMIT_NANOS) {
                return rung;
            }
        }
        return -1;
    }

    // What this region adds to the cost of an average tick at its current rate.
    private static long contribution(Region region) {
        return (long) (region.costNanos() / region.slowdown());
    }

    // How long an average tick's region work will take.
    //
    // Serially that is the sum. In parallel it is the makespan, estimated as the larger of the
    // biggest single region and the total spread evenly over the lanes. These are the standard lower
    // bounds, and close enough for a control loop that only has to pick a power-of-two divisor.
    static long projectedTickNanos(List<Region> regions, int lanes) {
        long sum = 0;
        long largest = 0;
        for (Region region : regions) {
            long contribution = contribution(region);
            sum += contribution;
            largest = Math.max(largest, contribution);
        }
        return lanes <= 1 ? sum : Math.max(largest, sum / lanes);
    }

    // Lanes actually available to region work.
    //
    // Never more than the number of regions: eight idle workers do not make one region cheaper.
    static int parallelLanes(int regionCount) {
        if (!Config.parallelTickingConfigured()
            || !RegionTracker.parallelAllowed()
            || !RegionWorkers.isRunning()) {
            return 1;
        }
        return Math.max(1, Math.min(RegionWorkers.poolSize(), regionCount));
    }
}
