package org.texboobcat.wcpu.neoforge.mixin;

import net.neoforged.fml.loading.FMLPaths;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.texboobcat.wcpu.SpecialRules;

import java.util.List;
import java.util.Set;

// Applies a mixin from wcpu.special.mixins.json only when the special rule that owns it is on. This
// runs while Mixin reads the config, before the game's own config is loaded, so it reads the
// switch file directly.
public final class WcpuSpecialMixinPlugin implements IMixinConfigPlugin {

    @Override
    public void onLoad(String mixinPackage) {
        SpecialRules.load(FMLPaths.CONFIGDIR.get());
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return SpecialRules.mixinAllowed(mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1));
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
        // Nothing to add: the mixin list is in the config file.
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        // Nothing to do before applying.
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        // Nothing to do after applying.
    }
}
