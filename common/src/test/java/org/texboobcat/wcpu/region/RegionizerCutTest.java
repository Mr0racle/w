package org.texboobcat.wcpu.region;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionizerCutTest {

    static final class Recorder implements RegionizerListener {
        final List<String> events = new ArrayList<>();

        @Override
        public void onRegionsMerged(Region survivor, List<Region> merged) {
            events.add("merged:" + survivor.id() + "<-" + merged.size());
        }

        @Override
        public void onRegionSplit(Region original, List<Region> splitOff) {
            events.add("split:" + original.id() + "->" + splitOff.size());
        }
    }

    // sectionShift 2 (4x4 chunks per section), mergeRadius 2, as in the default config
    private static Regionizer regionizer(RegionizerListener listener) {
        return new Regionizer(2, 2, listener);
    }

    private static void add(Regionizer r, int sx, int sz) {
        r.queueAddChunk(sx * 4, sz * 4);
    }

    // A strip of 6 sections along x, all one region before any cut.
    private static Regionizer strip(RegionizerListener listener) {
        Regionizer r = regionizer(listener);
        for (int x = 0; x < 6; x++) {
            add(r, x, 0);
        }
        r.update();
        assertEquals(1, r.regionCount());
        return r;
    }

    private static final CutLine MIDDLE = new CutLine(CutLine.Axis.X, 3, -5, 5);

    @Test
    void cutSplitsARegionIntoTwoSiblings() {
        Recorder rec = new Recorder();
        Regionizer r = strip(rec);

        assertEquals(1, r.applyCut(MIDDLE));

        assertEquals(2, r.regionCount());
        Region left = r.regionForChunk(0, 0);
        Region right = r.regionForChunk(5 * 4, 0);
        assertNotSame(left, right);
        assertEquals(3, left.sectionCount());
        assertEquals(3, right.sectionCount());
        assertTrue(r.siblingsOf(left).contains(right));
        assertTrue(r.siblingsOf(right).contains(left));
        assertTrue(rec.events.contains("split:" + left.id() + "->1")
            || rec.events.contains("split:" + right.id() + "->1"));
    }

    @Test
    void everySectionBelongsToExactlyOneHalf() {
        Regionizer r = strip(RegionizerListener.NOOP);
        r.applyCut(MIDDLE);

        int total = 0;
        for (Region region : r.regions()) {
            total += region.sectionCount();
        }
        assertEquals(6, total);
        for (int x = 0; x < 6; x++) {
            assertEquals(x < 3 ? r.regionForChunk(0, 0) : r.regionForChunk(20, 0),
                r.regionForChunk(x * 4, 0));
        }
    }

    @Test
    void newSectionNextToACutJoinsItsOwnSideOnly() {
        Regionizer r = strip(RegionizerListener.NOOP);
        r.applyCut(MIDDLE);
        Region left = r.regionForChunk(0, 0);
        Region right = r.regionForChunk(20, 0);

        add(r, 2, 1); // left of the line, but within mergeRadius of the right half too
        r.update();

        assertSame(left, r.regionForChunk(2 * 4, 1 * 4));
        assertEquals(2, r.regionCount());
        assertEquals(3, right.sectionCount());
    }

    @Test
    void cutDoesNotTouchAnUnrelatedRegionOnTheSameCoordinate() {
        Regionizer r = strip(RegionizerListener.NOOP);
        add(r, 2, 40); // far away in z, outside the cut's span
        add(r, 3, 40);
        r.update();
        assertEquals(2, r.regionCount());

        r.applyCut(MIDDLE);

        assertEquals(3, r.regionCount(), "only the strip is cut");
        assertEquals(2, r.regionForChunk(2 * 4, 40 * 4).sectionCount());
    }

    @Test
    void removingTheCutMergesTheHalvesBack() {
        Recorder rec = new Recorder();
        Regionizer r = strip(rec);
        r.applyCut(MIDDLE);

        assertEquals(1, r.removeCut(MIDDLE));

        assertEquals(1, r.regionCount());
        assertEquals(6, r.regions().iterator().next().sectionCount());
        assertFalse(r.hasCuts());
        assertTrue(rec.events.stream().anyMatch(e -> e.startsWith("merged:")));
    }

    @Test
    void cuttingTwiceIsANoOp() {
        Regionizer r = strip(RegionizerListener.NOOP);
        r.applyCut(MIDDLE);
        assertEquals(0, r.applyCut(MIDDLE));
        assertEquals(1, r.cuts().size());
        assertEquals(2, r.regionCount());
    }

    @Test
    void removingAnUnknownCutDoesNothing() {
        Regionizer r = strip(RegionizerListener.NOOP);
        assertEquals(0, r.removeCut(MIDDLE));
        assertEquals(1, r.regionCount());
    }

    @Test
    void noSiblingsWithoutCuts() {
        Regionizer r = strip(RegionizerListener.NOOP);
        assertTrue(r.siblingsOf(r.regions().iterator().next()).isEmpty());
    }

    @Test
    void naturalSplitStillWorksAroundACut() {
        Regionizer r = strip(RegionizerListener.NOOP);
        r.applyCut(MIDDLE);

        // sections 0 and 2 are within mergeRadius, so the left half stays one region
        r.queueRemoveChunk(1 * 4, 0);
        r.update();
        assertEquals(2, r.regionCount());

        // section 0 alone is still the left side: still one region on that side
        r.queueRemoveChunk(2 * 4, 0);
        r.update();
        assertEquals(2, r.regionCount());
    }

    @Test
    void cutLineSeparatesOnlyAcrossItsCoordinate() {
        long a = RegionSectionPos.pack(2, 0);
        long b = RegionSectionPos.pack(3, 0);
        long c = RegionSectionPos.pack(1, 0);
        assertTrue(MIDDLE.separates(a, b));
        assertFalse(MIDDLE.separates(a, c));
        assertEquals(0, MIDDLE.sideOf(a));
        assertEquals(1, MIDDLE.sideOf(b));
    }

    @Test
    void cutLineOutsideItsSpanSeparatesNothing() {
        CutLine narrow = new CutLine(CutLine.Axis.X, 3, 10, 12);
        assertFalse(narrow.separates(RegionSectionPos.pack(2, 0), RegionSectionPos.pack(3, 0)));
        assertTrue(narrow.separates(RegionSectionPos.pack(2, 11), RegionSectionPos.pack(3, 11)));
    }

    @Test
    void zAxisCutSplitsAColumn() {
        Regionizer r = regionizer(RegionizerListener.NOOP);
        for (int z = 0; z < 6; z++) {
            add(r, 0, z);
        }
        r.update();
        assertEquals(1, r.regionCount());

        r.applyCut(new CutLine(CutLine.Axis.Z, 3, -5, 5));

        assertEquals(2, r.regionCount());
    }

    @Test
    void invariantsHoldBeforeAndAfterACutAndAfterRemovingIt() {
        Regionizer r = strip(RegionizerListener.NOOP);
        assertTrue(r.verifyInvariants().isEmpty(), r.verifyInvariants().toString());

        r.applyCut(MIDDLE);
        assertTrue(r.verifyInvariants().isEmpty(), r.verifyInvariants().toString());

        r.removeCut(MIDDLE);
        assertTrue(r.verifyInvariants().isEmpty(), r.verifyInvariants().toString());
    }

    @Test
    void invariantsStayTrueWhileChunksComeAndGoAroundACut() {
        Regionizer r = strip(RegionizerListener.NOOP);
        r.applyCut(MIDDLE);

        for (int step = 0; step < 12; step++) {
            add(r, step % 6, 1 + step % 3);
            r.update();
            assertTrue(r.verifyInvariants().isEmpty(), "after adding: " + r.verifyInvariants());
        }
        for (int step = 0; step < 12; step++) {
            r.queueRemoveChunk((step % 6) * 4, (1 + step % 3) * 4);
            r.update();
            assertTrue(r.verifyInvariants().isEmpty(), "after removing: " + r.verifyInvariants());
        }
    }

    @Test
    void aCutIsActiveOnlyWhereItSeparatesSections() {
        Regionizer r = strip(RegionizerListener.NOOP);
        r.applyCut(MIDDLE);
        assertEquals(2, r.regionCount());
        assertTrue(r.cutIsActive(MIDDLE));
        assertFalse(r.cutIsActive(new CutLine(CutLine.Axis.X, 50, -5, 5)));
    }
}
