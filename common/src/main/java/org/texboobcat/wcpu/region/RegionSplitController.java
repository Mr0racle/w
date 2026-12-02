package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.longs.Long2LongMap;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

// Decides when to cut a heavy region in two and when to put the halves back together.
//
// A cut is expensive to apply (the level waits for its workers) and the halves share a seam where
// extra care is needed, so the controller is deliberately slow to cut and quick to give up:
//
// - it looks at the level only every EVAL_INTERVAL ticks;
// - a region must dominate the level for OVERLOAD_EVALS evaluations in a row;
// - after any cut or uncut it waits COOLDOWN_TICKS before cutting again, and four times longer
//   after a cut that was taken back for crossing the seam too often;
// - a cut is removed when its region has gone quiet, when it no longer separates anything, when
//   the regionizer's section ownership no longer adds up, or when the seam is crossed more than
//   MAX_CROSSINGS_PER_TICK times per tick on average.
//
// All world access goes through Host, so the policy is unit-testable. Main thread only. Contains
// no Minecraft types.
public final class RegionSplitController {

    public static final int EVAL_INTERVAL = 40;
    public static final int OVERLOAD_EVALS = 3;
    public static final int QUIET_EVALS = 6;
    public static final int COOLDOWN_TICKS = 600;
    public static final int MAX_CUTS = 2;
    public static final long MIN_REGION_NANOS = 6_000_000L;
    public static final double MIN_REGION_SHARE = 0.55;
    public static final long QUIET_NANOS = 2_000_000L;
    public static final double MAX_CROSSINGS_PER_TICK = 40.0;

    public interface Host {
        long serverTick();

        Regionizer regionizer();

        // How many worker threads can run regions at once.
        int lanes();

        long crossings();

        // Estimated load per section of the region.
        Long2LongMap sectionCosts(Region region);

        // Runs action once every region has finished, and rebuilds whatever depends on topology.
        void atBarrier(Runnable action);
    }

    private record ActiveCut(CutLine line, long cutTick, long crossingsAtCut, int quietEvals) {
        ActiveCut quieter(int evals) {
            return new ActiveCut(this.line, this.cutTick, this.crossingsAtCut, evals);
        }
    }

    private final Host host;
    private final SplitPlanner planner;
    private final List<ActiveCut> active = new ArrayList<>();
    private int overloadedRegion = -1;
    private int overloadStreak;
    private long cooldownUntil;
    private long lastCrossings;
    private long lastEvalTick;
    private int noisyEvals;
    private boolean paused;
    private String lastDecision = "nothing yet";
    private String notDominant = "no regions yet";

    public RegionSplitController(Host host, SplitPlanner planner) {
        this.host = host;
        this.planner = planner;
    }

    public void tick() {
        long now = this.host.serverTick();
        if (now - this.lastEvalTick < EVAL_INTERVAL) {
            return;
        }
        long elapsed = Math.max(1L, now - this.lastEvalTick);
        this.lastEvalTick = now;
        if (this.paused) {
            return;
        }
        reviewCuts(now, elapsed);
        considerCutting(now);
    }

    // Admin switch: while paused no new cut is made, and existing ones are removed.
    public void setPaused(boolean paused) {
        this.paused = paused;
        if (paused) {
            removeAll("paused by an admin");
        }
    }

    public boolean paused() {
        return this.paused;
    }

    public List<CutLine> cuts() {
        List<CutLine> lines = new ArrayList<>(this.active.size());
        for (ActiveCut cut : this.active) {
            lines.add(cut.line());
        }
        return lines;
    }

    public String lastDecision() {
        return this.lastDecision;
    }

    public long cooldownTicksLeft() {
        return Math.max(0L, this.cooldownUntil - this.host.serverTick());
    }

    // ---- removing -------------------------------------------------------------------------

    private void reviewCuts(long now, long elapsed) {
        long crossings = this.host.crossings();
        double perTick = (double) (crossings - this.lastCrossings) / elapsed;
        this.lastCrossings = crossings;
        this.noisyEvals = !this.active.isEmpty() && perTick > MAX_CROSSINGS_PER_TICK
            ? this.noisyEvals + 1 : 0;

        if (this.active.isEmpty()) {
            return;
        }
        if (this.noisyEvals >= 2) {
            removeAll(String.format("the seam was crossed %.0f times per tick", perTick));
            this.cooldownUntil = now + 4L * COOLDOWN_TICKS;
            return;
        }
        if (!ownershipAddsUp()) {
            SplitStats.selfCheckFailed();
            removeAll("section ownership did not add up");
            this.cooldownUntil = now + 4L * COOLDOWN_TICKS;
            return;
        }
        for (ActiveCut cut : new ArrayList<>(this.active)) {
            reviewOne(cut, now);
        }
    }

    private void reviewOne(ActiveCut cut, long now) {
        Regionizer regionizer = this.host.regionizer();
        if (!regionizer.cutIsActive(cut.line())) {
            remove(cut, "it no longer separates anything", now);
            return;
        }
        long cost = costOfSiblings(cut.line());
        int quiet = cost < QUIET_NANOS ? cut.quietEvals() + 1 : 0;
        if (quiet >= QUIET_EVALS) {
            remove(cut, "both halves are quiet", now);
            return;
        }
        this.active.set(this.active.indexOf(cut), cut.quieter(quiet));
    }

    private long costOfSiblings(CutLine line) {
        long total = 0L;
        for (Region region : this.host.regionizer().regions()) {
            if (touchesLine(region, line)) {
                total += region.costNanos();
            }
        }
        return total;
    }

    private static boolean touchesLine(Region region, CutLine line) {
        int near = line.coord();
        for (it.unimi.dsi.fastutil.longs.LongIterator it = region.sections().iterator(); it.hasNext(); ) {
            long section = it.nextLong();
            int along = line.axis() == CutLine.Axis.X
                ? RegionSectionPos.x(section) : RegionSectionPos.z(section);
            if (Math.abs(along - near) <= 3) {
                return true;
            }
        }
        return false;
    }

    // Every section belongs to exactly one region, and no region is empty.
    private boolean ownershipAddsUp() {
        Regionizer regionizer = this.host.regionizer();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (Region region : regionizer.regions()) {
            if (region.sectionCount() == 0) {
                return false;
            }
            for (it.unimi.dsi.fastutil.longs.LongIterator it = region.sections().iterator(); it.hasNext(); ) {
                long section = it.nextLong();
                if (!seen.add(section) || regionizer.regionForSection(section) != region) {
                    return false;
                }
            }
        }
        return true;
    }

    private void remove(ActiveCut cut, String why, long now) {
        this.host.atBarrier(() -> this.host.regionizer().removeCut(cut.line()));
        this.active.remove(cut);
        SplitStats.uncut();
        this.cooldownUntil = Math.max(this.cooldownUntil, now + COOLDOWN_TICKS);
        this.lastDecision = "removed cut " + cut.line() + ": " + why;
    }

    private void removeAll(String why) {
        long now = this.host.serverTick();
        for (ActiveCut cut : new ArrayList<>(this.active)) {
            remove(cut, why, now);
        }
    }

    // ---- cutting --------------------------------------------------------------------------

    private void considerCutting(long now) {
        if (this.host.lanes() < 2 || now < this.cooldownUntil || this.active.size() >= MAX_CUTS) {
            this.overloadStreak = 0;
            return;
        }
        Region heavy = dominantRegion();
        if (heavy == null) {
            this.overloadStreak = 0;
            this.lastDecision = this.notDominant;
            this.overloadedRegion = -1;
            return;
        }
        if (heavy.id() != this.overloadedRegion) {
            this.overloadedRegion = heavy.id();
            this.overloadStreak = 0;
        }
        if (++this.overloadStreak < OVERLOAD_EVALS) {
            return;
        }
        Optional<SplitPlanner.Choice> choice = this.planner.plan(heavy, this.host.sectionCosts(heavy));
        if (choice.isEmpty()) {
            this.lastDecision = "region#" + heavy.id() + " is heavy but has no quiet line to cut along";
            this.overloadStreak = 0;
            this.cooldownUntil = now + COOLDOWN_TICKS / 2;
            return;
        }
        cut(choice.get(), heavy, now);
    }

    private Region dominantRegion() {
        long total = 0L;
        Region heaviest = null;
        for (Region region : this.host.regionizer().regions()) {
            total += region.costNanos();
            if (heaviest == null || region.costNanos() > heaviest.costNanos()) {
                heaviest = region;
            }
        }
        if (heaviest == null) {
            this.notDominant = "no regions yet";
            return null;
        }
        double share = total <= 0L ? 0.0 : (double) heaviest.costNanos() / total;
        if (heaviest.costNanos() < MIN_REGION_NANOS || share < MIN_REGION_SHARE) {
            this.notDominant = String.format(
                "no region dominates: heaviest region#%d takes %.1f ms (needs %.0f) and %.0f%% of the work (needs %.0f%%)",
                heaviest.id(), heaviest.costNanos() / 1.0e6, MIN_REGION_NANOS / 1.0e6, 100.0 * share,
                100.0 * MIN_REGION_SHARE);
            return null;
        }
        return heaviest;
    }

    private void cut(SplitPlanner.Choice choice, Region heavy, long now) {
        CutLine line = choice.line();
        int[] splitCount = new int[1];
        this.host.atBarrier(() -> splitCount[0] = this.host.regionizer().applyCut(line));
        if (splitCount[0] == 0) {
            this.host.atBarrier(() -> this.host.regionizer().removeCut(line));
            this.lastDecision = "cut " + line + " did not separate region#" + heavy.id();
            this.cooldownUntil = now + COOLDOWN_TICKS;
            return;
        }
        this.active.add(new ActiveCut(line, now, this.host.crossings(), 0));
        SplitStats.cut(line);
        this.overloadStreak = 0;
        this.cooldownUntil = now + COOLDOWN_TICKS;
        this.lastDecision = String.format("cut region#%d along %s (seam %.0f%%, smaller half %.0f%%)",
            heavy.id(), line, 100.0 * choice.seamShare(), 100.0 * choice.balance());
    }
}
