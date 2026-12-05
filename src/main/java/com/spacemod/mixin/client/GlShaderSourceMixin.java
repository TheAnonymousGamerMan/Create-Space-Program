package com.spacemod.mixin.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.spacemod.client.corner.VeilShaderPatch;
import org.lwjgl.opengl.GL20;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.List;

/**
 * Catches vertex shaders compiled by Veil's own compiler (mods' Veil programs such as Create
 * Aeronautics' burner flame) at the last step, where every source passes, and hands them to
 * VeilShaderPatch. Vanilla's own programs are left to ShaderPatch.
 */
@Mixin(GlStateManager.class)
public abstract class GlShaderSourceMixin {
    @ModifyVariable(method = "glShaderSource", at = @At("HEAD"), argsOnly = true, ordinal = 0, remap = false)
    private static List<String> spacemod$veilFan(List<String> data, int shader) {
        if (data.size() != 1 || GL20.glGetShaderi(shader, GL20.GL_SHADER_TYPE) != GL20.GL_VERTEX_SHADER) return data;
        String src = data.get(0);
        if (src.contains("spacemod_warp") || !VeilShaderPatch.fromVeil()) return data;
        String out = VeilShaderPatch.patchAny(src);
        return out == src ? data : List.of(out);
    }
}
