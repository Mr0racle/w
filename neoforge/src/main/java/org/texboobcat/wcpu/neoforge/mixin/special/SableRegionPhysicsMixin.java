package org.texboobcat.wcpu.neoforge.mixin.special;

import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.texboobcat.wcpu.SableRegionPhysics;

// Special rule "sable-regions": the physics timestep follows the pace of the regions the
// sub-levels are in. See SableRegionPhysics. Sable computes the substep as 1.0 / 20.0 / substeps,
// which the compiler folds into the constant 0.05.
@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem", priority = 100)
public abstract class SableRegionPhysicsMixin {

    @Shadow
    @Final
    private ServerLevel level;

    @ModifyConstant(method = "tickPipelinePhysics", constant = @Constant(doubleValue = 0.05), require = 0)
    private double wcpu$scaleTime(double normal) {
        return normal * SableRegionPhysics.timeScale(this.level);
    }
}
