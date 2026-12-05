package com.spacemod.mixin.client;

import com.mojang.blaze3d.shaders.Shader;
import com.mojang.blaze3d.shaders.Uniform;
import com.spacemod.client.corner.FanUniforms;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Some renderers set the model-view matrix after the shader was applied and upload it by hand
 * (Sable sets each ship's pose this way). Re-derive the fan's model map whenever a patched
 * shader's ModelViewMat is uploaded, so it matches what is actually drawn.
 */
@Mixin(Uniform.class)
public abstract class UniformMixin {
    @Shadow @Final private Shader parent;

    @Shadow public abstract String getName();

    @Inject(method = "upload", at = @At("TAIL"))
    private void spacemod$modelViewChanged(CallbackInfo ci) {
        if (parent instanceof ShaderInstance shader && "ModelViewMat".equals(getName())) {
            FanUniforms.afterApply(shader);
        }
    }
}
