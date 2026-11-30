package org.texboobcat.wcpu.neoforge.mixin.special;

import java.util.List;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.texboobcat.wcpu.SableSubLevelIndex;

// Special rule "sable-index": the "which sub-levels intersect this box" query looks at a grid built
// after each tick instead of testing every sub-level. See SableSubLevelIndex.
@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.api.sublevel.SubLevelContainer", priority = 100)
public abstract class SableSubLevelIndexMixin {

    @Shadow
    @Final
    private List<Object> allSubLevels;

    @Unique
    private volatile SableSubLevelIndex wcpu$index;

    @Inject(method = "tick", at = @At("RETURN"), require = 0)
    private void wcpu$rebuildIndex(CallbackInfo ci) {
        this.wcpu$index = SableSubLevelIndex.build(this.allSubLevels);
    }

    @Inject(method = "queryIntersecting", at = @At("HEAD"), cancellable = true, require = 0)
    private void wcpu$queryIndex(@Coerce Object bounds, CallbackInfoReturnable<Iterable<?>> cir) {
        SableSubLevelIndex index = this.wcpu$index;
        if (index == null) {
            return;
        }
        List<Object> found = index.query(bounds, this.allSubLevels.size());
        if (found != null) {
            cir.setReturnValue(found);
        }
    }
}
