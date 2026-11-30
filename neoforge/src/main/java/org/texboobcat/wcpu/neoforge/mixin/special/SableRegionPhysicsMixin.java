package org.texboobcat.wcpu.neoforge.mixin.special;

import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.texboobcat.wcpu.SableRegionPhysics;

// Special rule "sable-regions": the physics step runs at the pace of the regions the sub-levels are
// in. See SableRegionPhysics.
@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem", priority = 100)
public abstract class SableRegionPhysicsMixin {

    @Shadow
    @Final
    private ServerLevel level;

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true, require = 0)
    private void wcpu$followRegions(CallbackInfo ci) {
        if (SableRegionPhysics.skipStep(this.level)) {
            ci.cancel();
        }
    }
}
