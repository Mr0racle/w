package org.texboobcat.wcpu.neoforge.mixin.special;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.texboobcat.wcpu.SableBlockChanges;

// Special rule "sable-colliders": a block change made by a region worker is queued instead of being
// handed to Sable on the worker's thread. See SableBlockChanges.
@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.SableCommonEvents", priority = 100)
public abstract class SableBlockChangeQueueMixin {

    @Inject(method = "handleBlockChange", at = @At("HEAD"), cancellable = true, require = 0)
    private static void wcpu$queueFromWorker(ServerLevel level, LevelChunk chunk, int x, int y, int z,
                                             BlockState oldState, BlockState newState, CallbackInfo ci) {
        if (SableBlockChanges.defer(level, chunk, x, y, z, oldState)) {
            ci.cancel();
        }
    }
}
