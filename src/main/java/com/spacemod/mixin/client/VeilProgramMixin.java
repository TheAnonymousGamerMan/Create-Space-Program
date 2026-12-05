package com.spacemod.mixin.client;

import com.spacemod.client.corner.FanUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Uploads the fan to Veil programs patched by VeilShaderPatch; names the others (diagnostics). */
@Pseudo
@Mixin(targets = "foundry.veil.impl.client.render.shader.program.ShaderProgramImpl", remap = false)
public abstract class VeilProgramMixin {
    @Inject(method = "bind", at = @At("TAIL"), require = 0)
    private void spacemod$noteBind(CallbackInfo ci) {
        if (FanUniforms.afterFlywheelBind()) return; // patched by VeilShaderPatch: fan uploaded
        if (!com.spacemod.client.corner.CornerRender.active || !com.spacemod.client.corner.CornerRender.inLevel) return;
        if (!SEEN.add(System.identityHashCode(this)) || SEEN.size() > 200) return;
        String name;
        try {
            name = String.valueOf(this.getClass().getMethod("getName").invoke(this));
        } catch (ReflectiveOperationException e) {
            name = this.getClass().getName();
        }
        FanUniforms.notBent("veil " + name);
    }

    private static final java.util.Set<Integer> SEEN = new java.util.HashSet<>();
}
