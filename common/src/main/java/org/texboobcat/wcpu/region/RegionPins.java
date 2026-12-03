package org.texboobcat.wcpu.region;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Admin settings for places rather than region numbers, saved with the world. A pin remembers one
// chunk of every section the region had when it was set; whichever region owns any of those chunks
// later (after a merge, a split or a restart) gets the settings. Main thread only.
public final class RegionPins extends SavedData {

    private static final String NAME = "wcpu_region_pins";
    private static final Factory<RegionPins> FACTORY = new Factory<>(RegionPins::new,
        RegionPins::load, DataFixTypes.SAVED_DATA_COMMAND_STORAGE);

    private final List<Pin> pins = new ArrayList<>();
    // Regions this store changed, so that it never resets settings made by anything else.
    private final Set<Region> applied = Collections.newSetFromMap(new IdentityHashMap<>());

    // rung -1 means no fixed rate.
    private record Pin(Set<Long> chunks, int rung, boolean isolated) {
    }

    public static RegionPins of(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, NAME);
    }

    public void setRung(LevelRegionIndex index, Region region, int rung) {
        change(index, region, rung, region.isolated());
    }

    public void setIsolated(LevelRegionIndex index, Region region, boolean isolated) {
        change(index, region, region.forcedRung(), isolated);
    }

    // Replaces every pin touching the region by one that covers them all and the region itself.
    private void change(LevelRegionIndex index, Region region, int rung, boolean isolated) {
        int shift = index.regionizer().sectionShift();
        Set<Long> chunks = new LinkedHashSet<>();
        this.pins.removeIf(pin -> {
            boolean touches = pin.chunks().stream()
                .anyMatch(chunk -> index.regionizer().regionForChunkLong(chunk) == region);
            if (touches) {
                chunks.addAll(pin.chunks());
            }
            return touches;
        });
        for (long section : region.sections().toLongArray()) {
            chunks.add(ChunkPos.asLong(RegionSectionPos.x(section) << shift,
                RegionSectionPos.z(section) << shift));
        }
        if (rung >= 0 || isolated) {
            this.pins.add(new Pin(chunks, rung, isolated));
        }
        setDirty();
        set(region, rung, isolated);
        this.applied.add(region);
    }

    // Gives every region the strongest settings among the pins it overlaps.
    public void apply(LevelRegionIndex index) {
        if (this.pins.isEmpty() && this.applied.isEmpty()) {
            return;
        }
        Map<Region, int[]> wanted = new HashMap<>();
        for (Pin pin : this.pins) {
            for (long chunk : pin.chunks()) {
                Region region = index.regionizer().regionForChunkLong(chunk);
                if (region != null) {
                    int[] values = wanted.computeIfAbsent(region, key -> new int[] {-1, 0});
                    values[0] = Math.max(values[0], pin.rung());
                    values[1] |= pin.isolated() ? 1 : 0;
                }
            }
        }
        this.applied.removeIf(region -> {
            if (!wanted.containsKey(region)) {
                set(region, -1, false);
                return true;
            }
            return false;
        });
        wanted.forEach((region, values) -> {
            set(region, values[0], values[1] != 0);
            this.applied.add(region);
        });
    }

    private static void set(Region region, int rung, boolean isolated) {
        region.setIsolated(isolated);
        if (region.forcedRung() == rung) {
            return;
        }
        region.setForcedRung(rung);
        if (rung < 0) {
            // Start from full speed again; the adaptive policy slows it at once if it needs to.
            region.setTickDivisor(1);
            region.setRelax(-1, 0);
        }
    }

    // Removes every pin of this level, including those whose chunks are not loaded.
    public int clear() {
        int removed = this.pins.size();
        this.pins.clear();
        this.applied.forEach(region -> set(region, -1, false));
        this.applied.clear();
        setDirty();
        return removed;
    }

    private static RegionPins load(CompoundTag tag, HolderLookup.Provider registries) {
        RegionPins result = new RegionPins();
        ListTag list = tag.getList("pins", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            Set<Long> chunks = new LinkedHashSet<>();
            for (long chunk : entry.getLongArray("chunks")) {
                chunks.add(chunk);
            }
            result.pins.add(new Pin(chunks, entry.getInt("rung"), entry.getBoolean("isolated")));
        }
        return result;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Pin pin : this.pins) {
            CompoundTag entry = new CompoundTag();
            entry.putLongArray("chunks", pin.chunks().stream().mapToLong(Long::longValue).toArray());
            entry.putInt("rung", pin.rung());
            entry.putBoolean("isolated", pin.isolated());
            list.add(entry);
        }
        tag.put("pins", list);
        return tag;
    }
}
