package org.texboobcat.wcpu.neoforge.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.texboobcat.wcpu.region.ForeignBlockEntities;

// A Create kinetic network recounts its stress and capacity by asking the level whether each member
// block entity is still at its position, and drops every member that is not (calculateStress /
// calculateCapacity). On a region worker that question is answered "none" for a member whose region is
// ticking right now, so a network that crosses regions (chain conveyors) permanently lost its
// generators from the capacity sum, and the energy never came back after a conveyor was broken.
// While the member's region runs, look at the chunk directly instead: a block entity that is really
// gone is still reported as gone.
@Pseudo
@Mixin(targets = "com.simibubi.create.content.kinetics.KineticNetwork", priority = 100)
public abstract class KineticNetworkPresenceMixin {

    private static final String GET = "Lnet/minecraft/world/level/Level;getBlockEntity("
        + "Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/entity/BlockEntity;";

    @WrapOperation(method = "calculateCapacity", require = 0, at = @At(value = "INVOKE", target = GET))
    private BlockEntity wcpu$capacityPresence(Level level, BlockPos pos, Operation<BlockEntity> original) {
        return wcpu$present(level, pos, original);
    }

    @WrapOperation(method = "calculateStress", require = 0, at = @At(value = "INVOKE", target = GET))
    private BlockEntity wcpu$stressPresence(Level level, BlockPos pos, Operation<BlockEntity> original) {
        return wcpu$present(level, pos, original);
    }

    private static BlockEntity wcpu$present(Level level, BlockPos pos, Operation<BlockEntity> original) {
        BlockEntity found = original.call(level, pos);
        if (found == null && ForeignBlockEntities.busyForeign(level, pos)) {
            return ForeignBlockEntities.peek(level, pos);
        }
        return found;
    }
}
