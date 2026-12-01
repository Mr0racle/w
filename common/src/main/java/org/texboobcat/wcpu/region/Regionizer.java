package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

// Groups entity-ticking sections into regions: connected components under Chebyshev distance
// <= mergeRadius.
//
// The separation invariant the design depends on is a consequence of that definition rather than
// an extra rule. If two ticking sections are within mergeRadius of each other they are in
// the same component, so two distinct regions are always more than mergeRadius
// sections apart. With shift 2 and radius 2 that is a guaranteed 128-block buffer, wider than mob
// target scans, pathfinder range and neighbor-update propagation.
//
// Changes are queued and applied only in update(), which runs on the main thread after
// the affected merge neighborhood is idle. Unrelated regions may keep ticking.
//
// Contains no Minecraft types.
public final class Regionizer {

    private final int sectionShift;
    private final int mergeRadius;
    private final RegionizerListener listener;

    private final Long2ObjectMap<Region> sectionToRegion = new Long2ObjectOpenHashMap<>();
    private final Int2ObjectMap<Region> regionsById = new Int2ObjectOpenHashMap<>();

    private final LongSet pendingAdd = new LongOpenHashSet();
    private final LongSet pendingRemove = new LongOpenHashSet();

    // Ticking chunks per section. A section stays in a region while at least one of its chunks is
    // ticking, so chunk churn inside a section costs nothing.
    private final Long2ObjectMap<LongSet> chunksBySection = new Long2ObjectOpenHashMap<>();

    // Active cuts. Empty unless the region-split special rule has cut a region in two.
    private final List<CutLine> cuts = new ArrayList<>();

    private int nextRegionId = 1;
    private long mergeCount;
    private long splitCount;

    public Regionizer(int sectionShift, int mergeRadius, RegionizerListener listener) {
        if (sectionShift < 0 || sectionShift > 8) {
            throw new IllegalArgumentException("sectionShift out of range: " + sectionShift);
        }
        if (mergeRadius < 1) {
            throw new IllegalArgumentException("mergeRadius must be >= 1: " + mergeRadius);
        }
        this.sectionShift = sectionShift;
        this.mergeRadius = mergeRadius;
        this.listener = listener;
    }

    public int sectionShift() {
        return this.sectionShift;
    }

    public int mergeRadius() {
        return this.mergeRadius;
    }

    public int regionCount() {
        return this.regionsById.size();
    }

    public Collection<Region> regions() {
        return Collections.unmodifiableCollection(this.regionsById.values());
    }

    public long mergeCount() {
        return this.mergeCount;
    }

    public long splitCount() {
        return this.splitCount;
    }

    public List<CutLine> cuts() {
        return Collections.unmodifiableList(this.cuts);
    }

    public boolean hasCuts() {
        return !this.cuts.isEmpty();
    }

    // Whether any cut stands between the two sections. Cheap when there are no cuts.
    public boolean separated(long a, long b) {
        for (int i = 0; i < this.cuts.size(); i++) {
            if (this.cuts.get(i).separates(a, b)) {
                return true;
            }
        }
        return false;
    }

    // Regions that touch region across a cut: closer than mergeRadius, kept apart on purpose. They
    // are the only regions a worker can reach without crossing the usual buffer.
    public List<Region> siblingsOf(Region region) {
        List<Region> found = new ArrayList<>(2);
        if (this.cuts.isEmpty()) {
            return found;
        }
        for (LongIterator it = region.sections().iterator(); it.hasNext(); ) {
            long section = it.nextLong();
            for (Region other : closeRegions(section)) {
                if (other != region && !found.contains(other)) {
                    found.add(other);
                }
            }
        }
        return found;
    }

    public Region regionForId(int id) {
        return this.regionsById.get(id);
    }

    public Region regionForSection(long section) {
        return this.sectionToRegion.get(section);
    }

    public Region regionForChunk(int chunkX, int chunkZ) {
        return this.sectionToRegion.get(RegionSectionPos.fromChunk(chunkX, chunkZ, this.sectionShift));
    }

    public Region regionForChunkLong(long chunkPos) {
        return this.sectionToRegion.get(RegionSectionPos.fromChunkLong(chunkPos, this.sectionShift));
    }

    // ---- queueing -------------------------------------------------------------------------

    // Chunk key uses the ChunkPos#asLong convention: x low 32 bits, z high 32 bits.
    private static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkZ << 32) | (chunkX & 0xFFFFFFFFL);
    }

    public void queueAddChunk(int chunkX, int chunkZ) {
        queueAddChunkLong(chunkKey(chunkX, chunkZ));
    }

    public void queueAddChunkLong(long chunkPos) {
        long section = RegionSectionPos.fromChunkLong(chunkPos, this.sectionShift);
        LongSet chunks = this.chunksBySection.get(section);
        if (chunks == null) {
            chunks = new LongOpenHashSet();
            this.chunksBySection.put(section, chunks);
        }
        if (chunks.add(chunkPos) && chunks.size() == 1) {
            this.pendingAdd.add(section);
            this.pendingRemove.remove(section);
        }
    }

    public void queueRemoveChunk(int chunkX, int chunkZ) {
        queueRemoveChunkLong(chunkKey(chunkX, chunkZ));
    }

    public void queueRemoveChunkLong(long chunkPos) {
        long section = RegionSectionPos.fromChunkLong(chunkPos, this.sectionShift);
        LongSet chunks = this.chunksBySection.get(section);
        if (chunks == null) {
            return;
        }
        if (chunks.remove(chunkPos) && chunks.isEmpty()) {
            this.chunksBySection.remove(section);
            this.pendingRemove.add(section);
            this.pendingAdd.remove(section);
        }
    }

    public boolean hasPendingChanges() {
        return !this.pendingAdd.isEmpty() || !this.pendingRemove.isEmpty();
    }

    // ---- apply ----------------------------------------------------------------------------

    // Applies queued changes on the main thread after their affected regions are idle.
    public void update() {
        if (!this.pendingRemove.isEmpty()) {
            LongSet removals = new LongOpenHashSet(this.pendingRemove);
            this.pendingRemove.clear();
            for (LongIterator it = removals.iterator(); it.hasNext(); ) {
                applyRemove(it.nextLong());
            }
        }
        if (!this.pendingAdd.isEmpty()) {
            LongSet additions = new LongOpenHashSet(this.pendingAdd);
            this.pendingAdd.clear();
            for (LongIterator it = additions.iterator(); it.hasNext(); ) {
                applyAdd(it.nextLong());
            }
        }
    }

    private void applyAdd(long section) {
        if (this.sectionToRegion.containsKey(section)) {
            return;
        }

        List<Region> neighbors = neighboringRegions(section);

        if (neighbors.isEmpty()) {
            Region region = new Region(this.nextRegionId++, this.sectionShift);
            region.addSection(section);
            this.regionsById.put(region.id(), region);
            this.sectionToRegion.put(section, region);
            this.listener.onRegionCreated(region);
            return;
        }

        Region survivor = largest(neighbors);
        survivor.addSection(section);
        this.sectionToRegion.put(section, survivor);

        if (neighbors.size() > 1) {
            absorb(survivor, neighbors);
        }
    }

    // Moves every region in others (except survivor itself) into survivor.
    private void absorb(Region survivor, List<Region> others) {
        List<Region> absorbed = new ArrayList<>(others.size());
        for (Region other : others) {
            if (other == survivor) {
                continue;
            }
            for (LongIterator it = other.sections().iterator(); it.hasNext(); ) {
                long s = it.nextLong();
                survivor.addSection(s);
                this.sectionToRegion.put(s, survivor);
            }
            this.regionsById.remove(other.id());
            absorbed.add(other);
        }
        this.mergeCount++;
        this.listener.onRegionsMerged(survivor, absorbed);
        for (Region dead : absorbed) {
            this.listener.onRegionDestroyed(dead);
        }
    }

    // ---- cuts -----------------------------------------------------------------------------

    // Adds a cut and splits every region it disconnects. Returns the number of regions split.
    // Runs on the main thread after the affected regions are idle, like update().
    public int applyCut(CutLine cut) {
        if (this.cuts.contains(cut)) {
            return 0;
        }
        this.cuts.add(cut);
        int split = 0;
        for (Region region : new ArrayList<>(this.regionsById.values())) {
            List<LongSet> components = connectedComponents(region.sections());
            if (components.size() > 1) {
                splitRegion(region, components);
                split++;
            }
        }
        return split;
    }

    // Removes a cut and merges the halves that now touch again. Returns the number of merges.
    public int removeCut(CutLine cut) {
        if (!this.cuts.remove(cut)) {
            return 0;
        }
        int merges = 0;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Region region : new ArrayList<>(this.regionsById.values())) {
                if (!this.regionsById.containsKey(region.id())) {
                    continue;
                }
                List<Region> touching = touchingRegions(region);
                if (!touching.isEmpty()) {
                    touching.add(region);
                    absorb(largest(touching), touching);
                    merges++;
                    changed = true;
                    break;
                }
            }
        }
        return merges;
    }

    // Whether the cut still keeps two parts of the world apart: some pair of sections within
    // mergeRadius of each other lies on opposite sides of it.
    public boolean cutIsActive(CutLine cut) {
        for (LongIterator it = this.sectionToRegion.keySet().iterator(); it.hasNext(); ) {
            long section = it.nextLong();
            int sx = RegionSectionPos.x(section);
            int sz = RegionSectionPos.z(section);
            for (int dx = -this.mergeRadius; dx <= this.mergeRadius; dx++) {
                for (int dz = -this.mergeRadius; dz <= this.mergeRadius; dz++) {
                    long near = RegionSectionPos.pack(sx + dx, sz + dz);
                    if (this.sectionToRegion.containsKey(near) && cut.separates(section, near)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // Checks the structure the rest of the mod relies on, and describes every way it is broken:
    // each section has exactly one owner, no region is empty, no cut is left over, and two distinct
    // regions are never within mergeRadius of each other unless a cut keeps them apart on purpose.
    public List<String> verifyInvariants() {
        List<String> problems = new ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (Region region : this.regionsById.values()) {
            if (region.sectionCount() == 0) {
                problems.add("region#" + region.id() + " has no sections");
            }
            for (LongIterator it = region.sections().iterator(); it.hasNext(); ) {
                long section = it.nextLong();
                if (!seen.add(section)) {
                    problems.add("section " + RegionSectionPos.toString(section) + " is in two regions");
                } else if (this.sectionToRegion.get(section) != region) {
                    problems.add("section " + RegionSectionPos.toString(section) + " of region#"
                        + region.id() + " is owned by another region in the lookup");
                }
                addCloseNeighbourProblems(region, section, problems);
            }
        }
        if (seen.size() != this.sectionToRegion.size()) {
            problems.add("the lookup holds " + this.sectionToRegion.size() + " sections but regions hold "
                + seen.size());
        }
        for (CutLine cut : this.cuts) {
            if (!cutIsActive(cut)) {
                problems.add("cut " + cut + " separates nothing");
            }
        }
        return problems;
    }

    private void addCloseNeighbourProblems(Region region, long section, List<String> problems) {
        int sx = RegionSectionPos.x(section);
        int sz = RegionSectionPos.z(section);
        for (int dx = -this.mergeRadius; dx <= this.mergeRadius; dx++) {
            for (int dz = -this.mergeRadius; dz <= this.mergeRadius; dz++) {
                long near = RegionSectionPos.pack(sx + dx, sz + dz);
                Region other = this.sectionToRegion.get(near);
                if (other != null && other != region && !separated(section, near)
                    && region.id() < other.id()) {
                    problems.add("region#" + region.id() + " and region#" + other.id()
                        + " are within mergeRadius at " + RegionSectionPos.toString(section)
                        + " with no cut between them");
                }
            }
        }
    }

    private List<Region> touchingRegions(Region region) {
        List<Region> found = new ArrayList<>(2);
        for (LongIterator it = region.sections().iterator(); it.hasNext(); ) {
            for (Region other : neighboringRegions(it.nextLong())) {
                if (other != region && !found.contains(other)) {
                    found.add(other);
                }
            }
        }
        return found;
    }

    private void applyRemove(long section) {
        Region region = this.sectionToRegion.remove(section);
        if (region == null) {
            return;
        }
        region.removeSection(section);

        if (region.sectionCount() == 0) {
            this.regionsById.remove(region.id());
            this.listener.onRegionDestroyed(region);
            return;
        }

        List<LongSet> components = connectedComponents(region.sections());
        if (components.size() <= 1) {
            return;
        }
        splitRegion(region, components);
    }

    private void splitRegion(Region region, List<LongSet> components) {
        // The largest component keeps the original region so that region identity is as stable as
        // possible; the rest become new regions.
        int largestIndex = largestComponent(components);

        List<Region> splitOff = new ArrayList<>(components.size() - 1);
        for (int i = 0; i < components.size(); i++) {
            if (i == largestIndex) {
                continue;
            }
            splitOff.add(splitComponent(region, components.get(i)));
        }

        this.splitCount++;
        this.listener.onRegionSplit(region, splitOff);
        for (Region fresh : splitOff) {
            this.listener.onRegionCreated(fresh);
        }
    }

    private static int largestComponent(List<LongSet> components) {
        int largest = 0;
        for (int i = 1; i < components.size(); i++) {
            if (components.get(i).size() > components.get(largest).size()) {
                largest = i;
            }
        }
        return largest;
    }

    private Region splitComponent(Region original, LongSet component) {
        Region fresh = new Region(this.nextRegionId++, this.sectionShift);
        fresh.addAllSections(component);
        this.regionsById.put(fresh.id(), fresh);
        for (LongIterator it = component.iterator(); it.hasNext(); ) {
            long section = it.nextLong();
            original.removeSection(section);
            this.sectionToRegion.put(section, fresh);
        }
        return fresh;
    }

    // Distinct regions owning a section within mergeRadius of section, not counting any that a cut
    // keeps apart.
    private List<Region> neighboringRegions(long section) {
        return regionsWithin(section, true);
    }

    // The same regions, but only the ones a cut keeps apart.
    private List<Region> closeRegions(long section) {
        List<Region> all = regionsWithin(section, false);
        List<Region> cutOff = new ArrayList<>(all.size());
        int sx = RegionSectionPos.x(section);
        int sz = RegionSectionPos.z(section);
        for (Region region : all) {
            if (touchesAcrossCut(region, sx, sz, section)) {
                cutOff.add(region);
            }
        }
        return cutOff;
    }

    private boolean touchesAcrossCut(Region region, int sx, int sz, long section) {
        for (int dx = -this.mergeRadius; dx <= this.mergeRadius; dx++) {
            for (int dz = -this.mergeRadius; dz <= this.mergeRadius; dz++) {
                long near = RegionSectionPos.pack(sx + dx, sz + dz);
                if ((dx != 0 || dz != 0) && this.sectionToRegion.get(near) == region
                    && separated(section, near)) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<Region> regionsWithin(long section, boolean honourCuts) {
        int sx = RegionSectionPos.x(section);
        int sz = RegionSectionPos.z(section);
        List<Region> found = new ArrayList<>(4);
        for (int dx = -this.mergeRadius; dx <= this.mergeRadius; dx++) {
            for (int dz = -this.mergeRadius; dz <= this.mergeRadius; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                long near = RegionSectionPos.pack(sx + dx, sz + dz);
                Region region = this.sectionToRegion.get(near);
                if (region != null && !found.contains(region)
                    && !(honourCuts && separated(section, near))) {
                    found.add(region);
                }
            }
        }
        return found;
    }

    private static Region largest(List<Region> regions) {
        Region best = regions.get(0);
        for (int i = 1; i < regions.size(); i++) {
            if (regions.get(i).sectionCount() > best.sectionCount()) {
                best = regions.get(i);
            }
        }
        return best;
    }

    // Connected components of sections under Chebyshev distance <= mergeRadius.
    private List<LongSet> connectedComponents(LongSet sections) {
        List<LongSet> components = new ArrayList<>();
        LongSet unvisited = new LongOpenHashSet(sections);

        while (!unvisited.isEmpty()) {
            long start = unvisited.iterator().nextLong();
            unvisited.remove(start);
            components.add(connectedComponent(start, unvisited));
        }
        return components;
    }

    private LongSet connectedComponent(long start, LongSet unvisited) {
        LongSet component = new LongOpenHashSet();
        component.add(start);
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        queue.enqueue(start);

        while (!queue.isEmpty()) {
            addConnectedNeighbors(queue.dequeueLong(), unvisited, component, queue);
        }
        return component;
    }

    private void addConnectedNeighbors(long current, LongSet unvisited, LongSet component,
                                       LongArrayFIFOQueue queue) {
        int cx = RegionSectionPos.x(current);
        int cz = RegionSectionPos.z(current);
        for (int dx = -this.mergeRadius; dx <= this.mergeRadius; dx++) {
            for (int dz = -this.mergeRadius; dz <= this.mergeRadius; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                long neighbor = RegionSectionPos.pack(cx + dx, cz + dz);
                if (!separated(current, neighbor) && unvisited.remove(neighbor)) {
                    component.add(neighbor);
                    queue.enqueue(neighbor);
                }
            }
        }
    }
}
