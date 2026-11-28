package org.texboobcat.wcpu.neoforge.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.texboobcat.wcpu.region.ForeignBlockEntities;

// removeInvalidConnections deletes a chain connection when level.getBlockEntity(target) is not a
// chain conveyor. On a region worker that read is answered "none" while the target's region is
// ticking, which would delete a healthy connection. Skip the pass until every target can be read.
@Pseudo
@Mixin(targets = "com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorBlockEntity", priority = 100)
public abstract class ChainConnectionCheckMixin {

    @Shadow
    public Set<BlockPos> connections;

    @WrapMethod(method = "removeInvalidConnections", require = 0)
    private void wcpu$keepConnectionsWhileForeignRegionRuns(Operation<Void> original) {
        BlockEntity self = (BlockEntity) (Object) this;
        for (BlockPos offset : this.connections) {
            if (ForeignBlockEntities.busyForeign(self.getLevel(), self.getBlockPos().offset(offset))) {
                return;
            }
        }
        original.call();
    }
}
