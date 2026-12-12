package com.spacemod.mixin;

import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

public final class RendererMixinPlugin implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String target, String mixin) {
        // Sodium overwrites the section renderer and weighted model selection. Even
        // optional injections fail during preparation, before instruction matching.
        return switch (mixin) {
            case "com.spacemod.mixin.client.VanillaTerrainMixin",
                 "com.spacemod.mixin.client.WeightedModelMixin" ->
                    LoadingModList.get().getModFileById("sodium") == null;
            default -> true;
        };
    }

    @Override public void onLoad(String pkg) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> targets, Set<String> others) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}
