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

// Special rule "sable-regions": the physics of a tick follows the pace of the regions the sub-levels
// are in, with fewer substeps. Sable divides a tick by the number of substeps, so fewer substeps
// mean longer ones and the bodies keep their speed. See SableRegionPhysics.
@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem", priority = 100)
public abstract class SableRegionPhysicsMixin {

    @Shadow
    @Final
    private ServerLevel level;

    @Inject(method = "tickPipelinePhysics", at = @At("HEAD"), require = 0)
    private void wcpu$beginPace(CallbackInfo ci) {
        SableRegionPhysics.begin(this.level, this);
    }

    @Inject(method = "tickPipelinePhysics", at = @At("RETURN"), require = 0)
    private void wcpu$endPace(CallbackInfo ci) {
        SableRegionPhysics.end();
    }
}
