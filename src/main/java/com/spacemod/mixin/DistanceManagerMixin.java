package com.spacemod.mixin;

import com.spacemod.flight.SpaceTickets;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Players high above a round planet don't hold vanilla's view-distance chunk tickets (see SpaceTickets). */
@Mixin(DistanceManager.class)
public abstract class DistanceManagerMixin {
    @Inject(method = "addPlayer", at = @At("HEAD"), cancellable = true)
    private void spacemod$spaceAdd(SectionPos pos, ServerPlayer player, CallbackInfo ci) {
        if (SpaceTickets.skipAdd(player)) ci.cancel();
    }

    @Inject(method = "removePlayer", at = @At("HEAD"), cancellable = true)
    private void spacemod$spaceRemove(SectionPos pos, ServerPlayer player, CallbackInfo ci) {
        if (SpaceTickets.skipRemove(player)) ci.cancel();
    }
}
