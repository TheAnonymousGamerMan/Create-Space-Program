package com.spacemod.mixin.client;

import com.spacemod.client.corner.FanUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Uploads the corner fan whenever Flywheel binds a program. */
@Pseudo
@Mixin(targets = "dev.engine_room.flywheel.backend.gl.shader.GlProgram", remap = false)
public abstract class FlywheelProgramMixin {
    @Inject(method = "bind", at = @At("TAIL"), require = 0)
    private void spacemod$fanUniforms(CallbackInfo ci) {
        FanUniforms.afterFlywheelBind();
    }
}
