package com.spacemod.mixin.client;

import com.spacemod.client.corner.EmptySection;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderSection.class)
public abstract class EmptySectionMixin implements EmptySection {
    @Unique private volatile AtomicBoolean spacemod$refresh;

    @Override
    public void spacemod$watch(AtomicBoolean refresh) {
        if (spacemod$refresh != refresh) spacemod$refresh = refresh;
    }

    @Inject(method = {"setDirty", "setCompiled", "reset"}, at = @At("RETURN"))
    private void spacemod$refreshVisibility(CallbackInfo ci) {
        AtomicBoolean refresh = spacemod$refresh;
        if (refresh != null) {
            spacemod$refresh = null;
            refresh.set(true);
        }
    }
}
