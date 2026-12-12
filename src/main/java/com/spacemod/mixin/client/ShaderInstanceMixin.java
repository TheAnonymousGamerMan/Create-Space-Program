package com.spacemod.mixin.client;

import com.spacemod.client.corner.FanUniforms;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ShaderInstance.class)
public abstract class ShaderInstanceMixin {

    // Veil can replace the linked program independently of a resource reload.
    @Inject(method = "updateLocations", at = @At("HEAD"))
    private void spacemod$relinked(CallbackInfo ci) {
        FanUniforms.relinked(((ShaderInstance) (Object) this).getId());
    }

    @Inject(method = "apply", at = @At("TAIL"))
    private void spacemod$fanUniforms(CallbackInfo ci) {
        FanUniforms.afterApply((ShaderInstance) (Object) this);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void spacemod$forget(CallbackInfo ci) {
        FanUniforms.clear();
    }
}
