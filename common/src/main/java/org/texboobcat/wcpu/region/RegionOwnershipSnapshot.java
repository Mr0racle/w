package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.ints.IntSets;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;

import javax.annotation.Nullable;

/**
 * Immutable worker-facing view of section ownership and the region-split seam.
 *
 * <p>The live Regionizer, Region.sections sets, and LevelRegionIndex state map are mutated on the
 * main thread. Worker checks must read this published view instead. The snapshot is constructed
 * completely and then swapped through an AtomicReference by LevelRegionIndex.</p>
 *
 * <p>RegionTickState references are intentionally shared: their activity flags are atomic or
 * volatile and must reflect current worker activity. The ownership and sibling mappings themselves
 * are copied and never mutated after publication.</p>
 *
 * <p>This snapshot is a consistent lookup view, not a read lease on an entity-section shard. The
 * existing affected-region barriers remain required for topology changes and foreign shard reads.</p>
 */
public final class RegionOwnershipSnapshot {

    public record Owner(int regionId, RegionTickState state) {
    }

    private final long version;
    private final int sectionShift;
    private final Long2ObjectMap<Owner> ownersBySection;
    private final Int2ObjectMap<IntSet> siblingsByRegion;

    private RegionOwnershipSnapshot(long version, int sectionShift,
                                    Long2ObjectMap<Owner> ownersBySection,
                                    Int2ObjectMap<IntSet> siblingsByRegion) {
        this.version = version;
        this.sectionShift = sectionShift;
        this.ownersBySection = Long2ObjectMaps.unmodifiable(ownersBySection);
        Int2ObjectOpenHashMap<IntSet> siblingCopy = new Int2ObjectOpenHashMap<>();
        for (Int2ObjectMap.Entry<IntSet> entry : siblingsByRegion.int2ObjectEntrySet()) {
            siblingCopy.put(entry.getIntKey(), IntSets.unmodifiable(
                new IntOpenHashSet(entry.getValue())));
        }
        this.siblingsByRegion = Int2ObjectMaps.unmodifiable(siblingCopy);
    }

    public static RegionOwnershipSnapshot empty() {
        return new RegionOwnershipSnapshot(0L, 0,
            new Long2ObjectOpenHashMap<>(), Int2ObjectMaps.emptyMap());
    }

    /**
     * Builds a complete ownership view from a quiescent topology.
     *
     * <p>Call only on the main thread after the topology mutation and all RegionizerListener
     * callbacks have completed. A missing state or duplicate section indicates a broken invariant.
     * The caller must handle this failure without replacing the currently published snapshot.</p>
     */
    public static RegionOwnershipSnapshot capture(long version, Regionizer regionizer,
                                                   Int2ObjectMap<RegionTickState> states) {
        Long2ObjectOpenHashMap<Owner> owners = new Long2ObjectOpenHashMap<>();
        Int2ObjectOpenHashMap<IntSet> siblings = new Int2ObjectOpenHashMap<>();

        for (Region region : regionizer.regions()) {
            RegionTickState state = states.get(region.id());
            if (state == null) {
                throw new IllegalStateException(
                    "region #" + region.id() + " has no tick state while publishing topology");
            }

            Owner owner = new Owner(region.id(), state);
            for (LongIterator it = region.sections().iterator(); it.hasNext(); ) {
                long section = it.nextLong();
                Owner previous = owners.put(section, owner);
                if (previous != null) {
                    throw new IllegalStateException(
                        "section " + RegionSectionPos.toString(section)
                            + " is assigned to more than one region");
                }
            }

            if (regionizer.hasCuts()) {
                var regionSiblings = regionizer.siblingsOf(region);
                if (!regionSiblings.isEmpty()) {
                    IntOpenHashSet siblingIds = new IntOpenHashSet(regionSiblings.size());
                    for (Region sibling : regionSiblings) {
                        siblingIds.add(sibling.id());
                    }
                    siblings.put(region.id(), siblingIds);
                }
            }
        }

        return new RegionOwnershipSnapshot(version, regionizer.sectionShift(), owners, siblings);
    }

    public long version() {
        return this.version;
    }

    public int sectionCount() {
        return this.ownersBySection.size();
    }

    @Nullable
    public Owner ownerForSection(long section) {
        return this.ownersBySection.get(section);
    }

    @Nullable
    public Owner ownerForChunk(long chunkPos) {
        return ownerForSection(RegionSectionPos.fromChunkLong(chunkPos, this.sectionShift));
    }

    public boolean ownsChunk(int regionId, long chunkPos) {
        Owner owner = ownerForChunk(chunkPos);
        return owner != null && owner.regionId() == regionId;
    }

    /**
     * Allows a shard write by its owning region or by a region with a section in the surrounding
     * 3x3 cell neighborhood, preserving the existing one-cell movement-spill rule.
     */
    public boolean ownsSectionOrNeighbour(int regionId, long section) {
        int x = RegionSectionPos.x(section);
        int z = RegionSectionPos.z(section);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Owner owner = ownerForSection(RegionSectionPos.pack(x + dx, z + dz));
                if (owner != null && owner.regionId() == regionId) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether the chunk belongs to a region separated from mine by an active cut. */
    public boolean isSibling(int mineRegionId, long chunkPos) {
        return isSiblingSection(mineRegionId,
            RegionSectionPos.fromChunkLong(chunkPos, this.sectionShift));
    }

    /** Whether the region owning a section is separated from mine by an active cut. */
    public boolean isSiblingSection(int mineRegionId, long section) {
        Owner owner = ownerForSection(section);
        if (owner == null || owner.regionId() == mineRegionId) {
            return false;
        }
        IntSet siblings = this.siblingsByRegion.get(mineRegionId);
        return siblings != null && siblings.contains(owner.regionId());
    }
}
