package com.spacemod.mixin;

import com.spacemod.flight.Flight;
import com.spacemod.flight.FlightConfig;
import com.spacemod.planet.Planets;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * High above a round planet (in orbit) a player only gets a few chunks around them: at orbital
 * speed the server could not generate terrain fast enough anyway, and from up there it is too
 * far below to see much of it.
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapAltitudeMixin {
    @Inject(method = "getPlayerViewDistance", at = @At("RETURN"), cancellable = true)
    private void spacemod$spaceViewDistance(ServerPlayer player, CallbackInfoReturnable<Integer> cir) {
        if (Planets.round(player.level().dimension()) == null) return;
        if (Flight.worldY(player) <= FlightConfig.SPACE_VIEW_Y.get()) return;
        cir.setReturnValue(Math.min(cir.getReturnValue(), FlightConfig.SPACE_VIEW_DISTANCE.get()));
    }
}
