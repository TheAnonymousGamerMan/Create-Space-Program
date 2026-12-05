package com.spacemod.mixin;

import com.spacemod.weather.Weather;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.FireBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Fire and the local weather (Nov 29): vanilla only checks for rain beside a fire (isNearRain,
 * through isRainingAt, now local) when the world-wide weather says it is raining, which on a
 * planet with local weather is never. There the world-wide gate is passed and the local check
 * decides.
 */
@Mixin(FireBlock.class)
public abstract class FireBlockWeatherMixin {
    @Redirect(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isRaining()Z"))
    private boolean spacemod$localGate(ServerLevel level) {
        return Weather.of(level) != null || level.isRaining();
    }
}
