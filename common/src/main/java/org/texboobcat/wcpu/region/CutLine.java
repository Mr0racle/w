package org.texboobcat.wcpu.region;

// An axis-aligned line between two columns (or rows) of sections that the regionizer must not
// connect across, even when the sections are closer than mergeRadius.
//
// A cut is the one deliberate exception to the invariant "distinct regions are more than
// mergeRadius sections apart". The two halves of a cut region sit side by side, so everything that
// relies on that buffer has to treat the halves as siblings. See Regionizer.siblingsOf.
//
// Axis X separates sections with x < coord from those with x >= coord; axis Z does the same on z.
// The line only applies to the span [lo, hi] of the other coordinate, so one cut cannot affect an
// unrelated region elsewhere in the same level that happens to share the coordinate.
//
// Contains no Minecraft types.
public record CutLine(Axis axis, int coord, int lo, int hi) {

    public enum Axis {
        X,
        Z
    }

    public CutLine {
        if (lo > hi) {
            throw new IllegalArgumentException("lo > hi: " + lo + " > " + hi);
        }
    }

    // Whether a link between the two sections would cross this line.
    public boolean separates(long a, long b) {
        int ax = RegionSectionPos.x(a);
        int az = RegionSectionPos.z(a);
        int bx = RegionSectionPos.x(b);
        int bz = RegionSectionPos.z(b);
        int sideA = this.axis == Axis.X ? ax : az;
        int sideB = this.axis == Axis.X ? bx : bz;
        if ((sideA < this.coord) == (sideB < this.coord)) {
            return false;
        }
        int otherA = this.axis == Axis.X ? az : ax;
        int otherB = this.axis == Axis.X ? bz : bx;
        return Math.min(otherA, otherB) <= this.hi && Math.max(otherA, otherB) >= this.lo;
    }

    // Which side of the line the section is on: 0 below coord, 1 at or above it.
    public int sideOf(long section) {
        int value = this.axis == Axis.X ? RegionSectionPos.x(section) : RegionSectionPos.z(section);
        return value < this.coord ? 0 : 1;
    }

    @Override
    public String toString() {
        return (this.axis == Axis.X ? "x" : "z") + "=" + this.coord + " [" + this.lo + ".." + this.hi + "]";
    }
}
