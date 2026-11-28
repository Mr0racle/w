package org.texboobcat.wcpu.neoforge.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.texboobcat.wcpu.region.ForeignBlockEntities;

// Create checks, on every tick, that a kinetic block's source still exists, and drops the block's
// speed when level.getBlockEntity(source) is null. On a region worker that read is answered "none"
// while the source's region is ticking, so a network that crosses regions (a long chain conveyor)
// lost its energy. While the source cannot be read safely, skip the check for this tick.
@Pseudo
@Mixin(targets = "com.simibubi.create.content.kinetics.base.KineticBlockEntity", priority = 100)
public abstract class KineticSourceCheckMixin {

    @Shadow
    public BlockPos source;

    @WrapMethod(method = "validateKinetics", require = 0)
    private void wcpu$keepSourceWhileForeignRegionRuns(Operation<Void> original) {
        BlockEntity self = (BlockEntity) (Object) this;
        if (this.source != null && ForeignBlockEntities.busyForeign(self.getLevel(), this.source)) {
            return;
        }
        original.call();
    }
}
