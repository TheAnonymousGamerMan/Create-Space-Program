package com.spacemod.mixin.client;

import com.spacemod.client.MousePacing;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class ClientTaskTimingMixin {
    @Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runAllTasks()V"))
    private void spacemod$beginTasks(CallbackInfo ci) {
        MousePacing.Phase.CLIENT_TASKS.begin();
    }

    @Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runAllTasks()V", shift = At.Shift.AFTER))
    private void spacemod$endTasks(CallbackInfo ci) {
        MousePacing.Phase.CLIENT_TASKS.end();
    }
}
