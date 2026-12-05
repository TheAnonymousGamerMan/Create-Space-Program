package com.spacemod.mixin.client;

import com.spacemod.client.weather.WeatherClient;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Rain and snow drawn by the local weather (Nov 29). Vanilla draws precipitation in the columns
 * round the camera at one world-wide strength and asks each column's biome whether it rains, snows
 * or neither. Here the strength is the heaviest local rain near the camera (so rain a little way
 * off is still drawn when it is dry where you stand), and each column asks the local weather
 * there (none where it is dry, snow where it is freezing or the biome snows). The splash and sound
 * pass (tickRain) does the same.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererWeatherMixin {
    @Redirect(method = "renderSnowAndRain", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;getRainLevel(F)F"))
    private float spacemod$drawStrength(ClientLevel level, float partialTick) {
        return WeatherClient.nearbyRain(level, partialTick, level.getRainLevel(partialTick));
    }

    @Redirect(method = "renderSnowAndRain", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/biome/Biome;getPrecipitationAt(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/biome/Biome$Precipitation;"))
    private Biome.Precipitation spacemod$drawColumn(Biome biome, BlockPos pos) {
        return WeatherClient.column(biome, pos);
    }

    @Redirect(method = "tickRain", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;getRainLevel(F)F"))
    private float spacemod$soundStrength(ClientLevel level, float partialTick) {
        return WeatherClient.nearbyRain(level, partialTick, level.getRainLevel(partialTick));
    }

    @Redirect(method = "tickRain", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/biome/Biome;getPrecipitationAt(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/biome/Biome$Precipitation;"))
    private Biome.Precipitation spacemod$soundColumn(Biome biome, BlockPos pos) {
        return WeatherClient.column(biome, pos);
    }
}
