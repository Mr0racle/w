package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SplitPlannerTest {

    private static Region stripRegion(int length) {
        Regionizer r = new Regionizer(2, 2, RegionizerListener.NOOP);
        for (int x = 0; x < length; x++) {
            r.queueAddChunk(x * 4, 0);
        }
        r.update();
        return r.regions().iterator().next();
    }

    private static Long2LongMap load(long... perSection) {
        Long2LongMap map = new Long2LongOpenHashMap();
        for (int x = 0; x < perSection.length; x++) {
            map.put(RegionSectionPos.pack(x, 0), perSection[x]);
        }
        return map;
    }

    @Test
    void cutsThroughTheValleyBetweenTwoBases() {
        Region region = stripRegion(9);
        // two busy bases with a quiet street of three sections between them
        Optional<SplitPlanner.Choice> choice = new SplitPlanner().plan(region,
            load(40, 40, 0, 0, 0, 0, 0, 40, 40));

        assertTrue(choice.isPresent());
        CutLine line = choice.get().line();
        assertEquals(CutLine.Axis.X, line.axis());
        assertTrue(line.coord() >= 3 && line.coord() <= 6, "line in the quiet street: " + line);
        assertEquals(0.0, choice.get().seamShare());
    }

    @Test
    void cutsACompactBaseDownTheMiddleWhenThereIsNoValley() {
        Region region = stripRegion(8);
        SplitPlanner.Choice choice = new SplitPlanner().plan(region,
            load(10, 10, 10, 10, 10, 10, 10, 10)).orElseThrow();

        assertEquals(4, choice.line().coord(), "uniform load is cut in the middle");
        assertEquals(0.5, choice.balance(), 1e-9);
    }

    @Test
    void cutsABaseThatStartsAtSpawnBetweenSpawnAndTheBase() {
        Region region = stripRegion(5);
        // two quiet spawn sections, then a base of three busy ones
        SplitPlanner.Choice choice = new SplitPlanner().plan(region,
            load(2, 2, 30, 30, 30)).orElseThrow();

        assertTrue(choice.line().coord() >= 3, "the base is split, not the idle spawn off it: " + choice.line());
        assertTrue(choice.balance() >= 0.25);
    }

    @Test
    void refusesWhenOneHalfWouldCarryAlmostNothing() {
        Region region = stripRegion(2);
        assertTrue(new SplitPlanner().plan(region, load(100, 1)).isEmpty());
    }

    @Test
    void cutsARegionOfTwoSections() {
        Region region = stripRegion(2);
        assertEquals(1, new SplitPlanner().plan(region, load(50, 50)).orElseThrow().line().coord());
    }

    @Test
    void neverCutsASingleSection() {
        Region region = stripRegion(1);
        assertTrue(new SplitPlanner().plan(region, load(100)).isEmpty());
    }

    @Test
    void emptyLoadGivesNoCut() {
        Region region = stripRegion(8);
        assertTrue(new SplitPlanner().plan(region, load(0, 0, 0, 0, 0, 0, 0, 0)).isEmpty());
    }

    @Test
    void sameInputGivesTheSameLine() {
        Region region = stripRegion(9);
        Long2LongMap cost = load(40, 40, 0, 0, 0, 0, 0, 40, 40);
        SplitPlanner planner = new SplitPlanner();

        assertEquals(planner.plan(region, cost), planner.plan(region, cost));
    }

    @Test
    void aQuietSeamIsFoundWhenTheBasesAreUnequal() {
        Region region = stripRegion(9);
        // quiet sections 2..5: every line there has a zero seam and the smaller half carries 40%
        SplitPlanner.Choice choice = new SplitPlanner().plan(region,
            load(30, 30, 0, 0, 0, 0, 30, 30, 30)).orElseThrow();

        assertEquals(0.0, choice.seamShare());
        assertEquals(0.4, choice.balance(), 1e-9);
    }
}
