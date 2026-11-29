package org.texboobcat.wcpu.neoforge.mixin.special;

import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.texboobcat.wcpu.SableBlockChanges;

// Special rule "sable-colliders": the main thread passes the queued block changes to Sable at the
// start of its physics step, before the step reads the colliders.
@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem", priority = 100)
public abstract class SableBlockChangeDrainMixin {

    @Shadow
    @org.spongepowered.asm.mixin.Final
    private ServerLevel level;

    @Inject(method = "tick", at = @At("HEAD"), require = 0)
    private void wcpu$drainBlockChanges(CallbackInfo ci) {
        SableBlockChanges.drain(this.level);
    }
}
