package com.spacemod.mixin.client;

import com.llamalad7.mixinextras.sugar.Local;
import com.spacemod.client.corner.ShaderPatch;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Veil (shipped with Sable / Aeronautics) recompiles vanilla's shaders through its own GLSL
 * processor instead of vanilla's Program class, so the corner fan patch (ShaderPatch) is applied
 * to the source Veil is given. Matched by name so the mod still loads without Veil.
 */
@Pseudo
@Mixin(targets = "foundry.veil.impl.client.render.shader.processor.VanillaShaderProcessor", remap = false)
public abstract class VeilVanillaShaderMixin {

    @ModifyVariable(method = "modify", at = @At("HEAD"), argsOnly = true, ordinal = 1, require = 0)
    private static String spacemod$patchSource(String source,
                                               @Local(argsOnly = true, ordinal = 0) String shaderInstance,
                                               @Local(argsOnly = true, ordinal = 1) int type) {
        if (shaderInstance == null) return source;
        if (type == 0x8B30) return ShaderPatch.wantedFragment(shaderInstance) ? ShaderPatch.patchFragment(shaderInstance, source) : source; // GL_FRAGMENT_SHADER
        if (type != 0x8B31 || !ShaderPatch.wanted(shaderInstance)) return source; // GL_VERTEX_SHADER
        return ShaderPatch.patch(shaderInstance, source);
    }
}
