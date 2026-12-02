package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.LongIterator;

import java.util.Optional;

// Chooses where to cut a heavy region in two.
//
// Every line between two columns (or rows) of sections is a candidate. A line is good when the two
// halves carry similar load, so both workers have something to do, and when the sections right next
// to it are quiet, because that is where entities, block entities and neighbour updates can reach
// across to the sibling. A quiet valley is preferred, but a compact base has none, so a line through
// activity is still chosen when it balances the halves; the controller takes it back if the seam
// turns out to be crossed too often.
//
// A pure function of its inputs: no clocks, no randomness, deterministic tie-breaks. Contains no
// Minecraft types.
public final class SplitPlanner {

    /** Tunables. */
    public record Settings(
        double minHalfShare,    // each half must carry at least this share of the total load
        int minSections,        // a region with fewer sections is never cut
        int seamWidth,          // sections on each side of the line counted as the seam
        double seamPenalty      // how much of the seam's load share is subtracted from the score
    ) {
        public static final Settings DEFAULT = new Settings(0.25, 2, 1, 0.5);

        public Settings {
            if (minHalfShare <= 0.0 || minHalfShare > 0.5 || minSections < 2 || seamWidth < 1
                || seamPenalty < 0.0) {
                throw new IllegalArgumentException("invalid split settings");
            }
        }
    }

    /** A chosen line with how good it is. */
    public record Choice(CutLine line, double seamShare, double balance) {
        // More even halves are better; load next to the line costs, because that is where the two
        // halves can reach each other. A quiet valley wins over a balanced cut through activity.
        double score(double seamPenalty) {
            return this.balance - seamPenalty * this.seamShare;
        }
    }

    private final Settings settings;

    public SplitPlanner() {
        this(Settings.DEFAULT);
    }

    public SplitPlanner(Settings settings) {
        this.settings = settings;
    }

    // cost: load per section of the region (sections missing from the map count as zero).
    public Optional<Choice> plan(Region region, Long2LongMap cost) {
        if (region.sectionCount() < this.settings.minSections()) {
            return Optional.empty();
        }
        Extent extent = extent(region);
        long total = total(region, cost);
        if (total <= 0L) {
            return Optional.empty();
        }
        Choice best = null;
        for (CutLine.Axis axis : CutLine.Axis.values()) {
            Choice candidate = bestOnAxis(region, cost, extent, axis, total);
            if (candidate != null && better(candidate, best)) {
                best = candidate;
            }
        }
        return Optional.ofNullable(best);
    }

    private record Extent(int minX, int maxX, int minZ, int maxZ) {
    }

    private static Extent extent(Region region) {
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (LongIterator it = region.sections().iterator(); it.hasNext(); ) {
            long section = it.nextLong();
            minX = Math.min(minX, RegionSectionPos.x(section));
            maxX = Math.max(maxX, RegionSectionPos.x(section));
            minZ = Math.min(minZ, RegionSectionPos.z(section));
            maxZ = Math.max(maxZ, RegionSectionPos.z(section));
        }
        return new Extent(minX, maxX, minZ, maxZ);
    }

    private static long total(Region region, Long2LongMap cost) {
        long total = 0L;
        for (LongIterator it = region.sections().iterator(); it.hasNext(); ) {
            total += Math.max(0L, cost.get(it.nextLong()));
        }
        return total;
    }

    private Choice bestOnAxis(Region region, Long2LongMap cost, Extent extent, CutLine.Axis axis,
                              long total) {
        int lo = axis == CutLine.Axis.X ? extent.minX() : extent.minZ();
        int hi = axis == CutLine.Axis.X ? extent.maxX() : extent.maxZ();
        int spanLo = axis == CutLine.Axis.X ? extent.minZ() : extent.minX();
        int spanHi = axis == CutLine.Axis.X ? extent.maxZ() : extent.maxX();
        Choice best = null;
        // coord is the first column on the high side, so lo < coord <= hi
        for (int coord = lo + 1; coord <= hi; coord++) {
            CutLine line = new CutLine(axis, coord, spanLo, spanHi);
            Choice candidate = score(region, cost, line, total);
            if (candidate != null && better(candidate, best)) {
                best = candidate;
            }
        }
        return best;
    }

    private Choice score(Region region, Long2LongMap cost, CutLine line, long total) {
        long left = 0L;
        long right = 0L;
        long seam = 0L;
        int coord = line.coord();
        for (LongIterator it = region.sections().iterator(); it.hasNext(); ) {
            long section = it.nextLong();
            long weight = Math.max(0L, cost.get(section));
            int along = line.axis() == CutLine.Axis.X ? RegionSectionPos.x(section) : RegionSectionPos.z(section);
            if (line.sideOf(section) == 0) {
                left += weight;
            } else {
                right += weight;
            }
            if (along >= coord - this.settings.seamWidth() && along < coord + this.settings.seamWidth()) {
                seam += weight;
            }
        }
        double smaller = (double) Math.min(left, right) / total;
        double seamShare = (double) seam / total;
        if (smaller < this.settings.minHalfShare()) {
            return null;
        }
        return new Choice(line, seamShare, smaller);
    }

    private boolean better(Choice a, Choice b) {
        if (b == null) {
            return true;
        }
        double penalty = this.settings.seamPenalty();
        double scoreA = a.score(penalty);
        double scoreB = b.score(penalty);
        if (scoreA != scoreB) {
            return scoreA > scoreB;
        }
        if (a.line().axis() != b.line().axis()) {
            return a.line().axis() == CutLine.Axis.X;
        }
        return a.line().coord() < b.line().coord();
    }
}
