package com.spacemod.mixin;

import com.spacemod.worldgen.SphereSurface;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.synth.PerlinSimplexNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Frozen-ocean temperature (which water freezes) on the sphere. The three noise reads, in order:
 * FROZEN_TEMPERATURE_NOISE x0.05, BIOME_INFO_NOISE x0.2, BIOME_INFO_NOISE x0.09.
 */
@Mixin(targets = "net.minecraft.world.level.biome.Biome$TemperatureModifier$2")
public abstract class FrozenTemperatureMixin {
    @Redirect(method = "modifyTemperature", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/PerlinSimplexNoise;getValue(DDZ)D", ordinal = 0))
    private double spacemod$frozen(PerlinSimplexNoise noise, double x, double z, boolean offsets, BlockPos pos, float temperature) {
        double v = SphereSurface.simplex(SphereSurface.FROZEN_TEMPERATURE, pos, 0.05);
        return Double.isNaN(v) ? noise.getValue(x, z, offsets) : v;
    }

    @Redirect(method = "modifyTemperature", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/PerlinSimplexNoise;getValue(DDZ)D", ordinal = 1))
    private double spacemod$info1(PerlinSimplexNoise noise, double x, double z, boolean offsets, BlockPos pos, float temperature) {
        double v = SphereSurface.simplex(SphereSurface.BIOME_INFO, pos, 0.2);
        return Double.isNaN(v) ? noise.getValue(x, z, offsets) : v;
    }

    @Redirect(method = "modifyTemperature", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/PerlinSimplexNoise;getValue(DDZ)D", ordinal = 2))
    private double spacemod$info2(PerlinSimplexNoise noise, double x, double z, boolean offsets, BlockPos pos, float temperature) {
        double v = SphereSurface.simplex(SphereSurface.BIOME_INFO, pos, 0.09);
        return Double.isNaN(v) ? noise.getValue(x, z, offsets) : v;
    }
}
