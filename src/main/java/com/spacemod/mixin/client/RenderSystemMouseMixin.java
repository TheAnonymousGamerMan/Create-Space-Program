package com.spacemod.mixin.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.spacemod.client.MousePacing;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.Shadow;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderSystem.class)
public abstract class RenderSystemMouseMixin {
    @Inject(method = "flipFrame", at = @At("HEAD"))
    private static void spacemod$frame(long window, CallbackInfo ci) {
        MousePacing.frame();
        MousePacing.Phase.PRESENT.begin();
    }

    @Inject(method = "flipFrame", at = @At("RETURN"))
    private static void spacemod$endPresent(long window, CallbackInfo ci) {
        MousePacing.Phase.PRESENT.end();
    }

    @Inject(method = "pollEvents", at = @At("HEAD"))
    private static void spacemod$beforePoll(CallbackInfo ci) {
        MousePacing.beforePoll();
    }

    @Inject(method = "pollEvents", at = @At("RETURN"))
    private static void spacemod$afterPoll(CallbackInfo ci) {
        MousePacing.afterPoll();
    }

    @Shadow
    private static void pollEvents() { throw new AssertionError(); }

    // GLFW's timed wait also drains the message queue one report at a time.
    // Poll once at the deadline to include movement in the next input tick.
    @WrapOperation(method = "limitDisplayFPS", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwWaitEventsTimeout(D)V", remap = false))
    private static void spacemod$wait(double seconds, Operation<Void> original) {
        if (MousePacing.active() && seconds <= 0.034) {
            java.util.concurrent.locks.LockSupport.parkNanos((long) (seconds * 1e9));
            pollEvents();
        } else {
            original.call(seconds);
        }
    }
}
