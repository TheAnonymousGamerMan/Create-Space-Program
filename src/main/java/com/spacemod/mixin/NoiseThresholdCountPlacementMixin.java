package com.spacemod.mixin;

import com.spacemod.worldgen.SphereSurface;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.placement.NoiseThresholdCountPlacement;
import net.minecraft.world.level.levelgen.synth.PerlinSimplexNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Flower/grass patch density (noise_threshold_count) on the sphere. */
@Mixin(NoiseThresholdCountPlacement.class)
public abstract class NoiseThresholdCountPlacementMixin {
    @Redirect(method = "count", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/PerlinSimplexNoise;getValue(DDZ)D"))
    private double spacemod$sphere(PerlinSimplexNoise noise, double x, double z, boolean offsets, RandomSource random, BlockPos pos) {
        double v = SphereSurface.simplex(SphereSurface.BIOME_INFO, pos, 1.0 / 200.0);
        return Double.isNaN(v) ? noise.getValue(x, z, offsets) : v;
    }
}
