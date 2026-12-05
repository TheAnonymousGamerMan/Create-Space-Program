package com.spacemod.mixin.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.shaders.Program;
import com.spacemod.client.corner.ShaderPatch;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.io.InputStream;
import java.util.List;

/** Adds the corner fan to vanilla's world vertex shaders as they are compiled (see ShaderPatch). */
@Mixin(Program.class)
public abstract class ProgramMixin {

    @Redirect(method = "compileShaderInternal",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/GlStateManager;glShaderSource(ILjava/util/List;)V"))
    private static void spacemod$patchSource(int shader, List<String> source, Program.Type type, String name,
                                             InputStream data, String sourceName, GlslPreprocessor preprocessor) {
        if (type == Program.Type.VERTEX && ShaderPatch.wanted(name)) {
            String patched = ShaderPatch.patch(name, String.join("", source));
            GlStateManager.glShaderSource(shader, List.of(patched));
            return;
        }
        if (type == Program.Type.FRAGMENT && ShaderPatch.wantedFragment(name)) {
            GlStateManager.glShaderSource(shader, List.of(ShaderPatch.patchFragment(name, String.join("", source))));
            return;
        }
        GlStateManager.glShaderSource(shader, source);
    }
}
