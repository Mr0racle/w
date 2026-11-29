package org.texboobcat.wcpu.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.texboobcat.wcpu.region.PhaseStats;

// Sable steps its physics at the start of every level tick, on the main thread, before wcpu hands
// regions to the workers. This only times that step so /wcpu phases shows what it costs.
@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem", priority = 100)
public abstract class SablePhysicsTimingMixin {

    @Unique
    private long wcpu$started;

    @Inject(method = "tick", at = @At("HEAD"), require = 0)
    private void wcpu$physicsBegin(CallbackInfo ci) {
        this.wcpu$started = PhaseStats.begin(PhaseStats.Phase.SABLE_PHYSICS);
    }

    @Inject(method = "tick", at = @At("RETURN"), require = 0)
    private void wcpu$physicsEnd(CallbackInfo ci) {
        PhaseStats.end(PhaseStats.Phase.SABLE_PHYSICS, this.wcpu$started);
    }
}
