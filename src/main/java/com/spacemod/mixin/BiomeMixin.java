package com.spacemod.mixin;

import com.spacemod.worldgen.SphereSurface;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.synth.PerlinSimplexNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Height-adjusted temperature (snow line on mountains) on the sphere. */
@Mixin(Biome.class)
public abstract class BiomeMixin {
    @Redirect(method = "getHeightAdjustedTemperature", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/PerlinSimplexNoise;getValue(DDZ)D"))
    private double spacemod$temperatureNoise(PerlinSimplexNoise noise, double x, double z, boolean offsets, BlockPos pos) {
        double v = SphereSurface.simplex(SphereSurface.TEMPERATURE, pos, 1.0 / 8.0);
        return Double.isNaN(v) ? noise.getValue(x, z, offsets) : v;
    }
}
