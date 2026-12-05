package com.spacemod.mixin.client;

import com.llamalad7.mixinextras.sugar.Local;
import com.spacemod.client.corner.VeilShaderPatch;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.List;

/** Hands mods' Veil vertex shaders to VeilShaderPatch just before they are compiled. */
@Pseudo
@Mixin(targets = "foundry.veil.impl.client.render.shader.compiler.DirectShaderCompiler", remap = false)
public abstract class VeilCompileMixin {
    @ModifyArg(method = "compile", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/GlStateManager;glShaderSource(ILjava/util/List;)V"), index = 1, require = 0)
    private List<String> spacemod$fan(List<String> sources, @Local(argsOnly = true) int type, @Local ResourceLocation sourceId) {
        if (type != 0x8B31 || sourceId == null || sources.size() != 1) return sources; // GL_VERTEX_SHADER
        String patched = VeilShaderPatch.patch(sourceId.toString(), sources.get(0));
        return patched == sources.get(0) ? sources : List.of(patched);
    }
}
