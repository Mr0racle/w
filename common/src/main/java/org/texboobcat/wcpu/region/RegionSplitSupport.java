package org.texboobcat.wcpu.region;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;


// Helpers for the region-split rule that read the world, kept out of LevelRegionIndex.
final class RegionSplitSupport {

    private RegionSplitSupport() {
    }

    // Per-section load estimate for choosing a cut: ticking chunks, block entities and entities.
    static Long2LongMap sectionCosts(ServerLevel level, Regionizer regionizer, Region region,
                                     RegionTickState state) {
        Long2LongMap costs = new Long2LongOpenHashMap();
        int shift = regionizer.sectionShift();
        for (LongIterator it = region.sections().iterator(); it.hasNext(); ) {
            long section = it.nextLong();
            costs.put(section, chunkWeight(level, section, shift));
        }
        if (state != null) {
            for (Int2ObjectMap.Entry<Entity> entry : state.entries()) {
                ChunkPos pos = entry.getValue().chunkPosition();
                costs.merge(RegionSectionPos.fromChunk(pos.x, pos.z, shift), 4L, Long::sum);
            }
        }
        return costs;
    }

    private static long chunkWeight(ServerLevel level, long section, int shift) {
        int width = 1 << shift;
        int chunkX = RegionSectionPos.x(section) << shift;
        int chunkZ = RegionSectionPos.z(section) << shift;
        long weight = 0L;
        for (int dx = 0; dx < width; dx++) {
            for (int dz = 0; dz < width; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX + dx, chunkZ + dz);
                if (chunk != null) {
                    weight += 1L + chunk.getBlockEntities().size();
                }
            }
        }
        return weight;
    }
}
