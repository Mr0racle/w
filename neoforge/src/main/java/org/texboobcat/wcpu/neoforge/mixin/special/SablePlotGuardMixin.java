package org.texboobcat.wcpu.neoforge.mixin.special;

import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.texboobcat.wcpu.SablePlotGuard;

// Special rule "sable-plot-guard": no chunk is generated inside Sable's plot grid. See SablePlotGuard.
@Mixin(ServerChunkCache.class)
public abstract class SablePlotGuardMixin {

    @Shadow
    @Final
    ServerLevel level;

    @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)"
        + "Lnet/minecraft/world/level/chunk/ChunkAccess;", at = @At("HEAD"), cancellable = true)
    private void wcpu$noGenerationInPlots(int x, int z, ChunkStatus status, boolean load,
                                          CallbackInfoReturnable<ChunkAccess> cir) {
        if (!SablePlotGuard.blocks(this.level, x, z)) {
            return;
        }
        if (!load) {
            cir.setReturnValue(null);
            return;
        }
        cir.setReturnValue(new EmptyLevelChunk(this.level, new ChunkPos(x, z),
            this.level.registryAccess().registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.PLAINS)));
    }
}
