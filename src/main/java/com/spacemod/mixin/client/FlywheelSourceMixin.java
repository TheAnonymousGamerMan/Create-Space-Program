package com.spacemod.mixin.client;

import com.spacemod.client.corner.FlywheelShaderPatch;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.function.Function;

/** Hands Flywheel's shader sources to FlywheelShaderPatch as they are read. */
@Pseudo
@Mixin(targets = "dev.engine_room.flywheel.backend.glsl.ShaderSources$SourceFinder", remap = false)
public abstract class FlywheelSourceMixin {
    @ModifyArg(method = "readResource", at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/backend/glsl/SourceFile;parse(Ljava/util/function/Function;Lnet/minecraft/resources/ResourceLocation;Ljava/lang/String;)Ldev/engine_room/flywheel/backend/glsl/LoadResult;"),
            index = 2, require = 0)
    private String spacemod$fan(Function<?, ?> finder, ResourceLocation name, String source) {
        return FlywheelShaderPatch.patch(name.toString(), source);
    }
}
