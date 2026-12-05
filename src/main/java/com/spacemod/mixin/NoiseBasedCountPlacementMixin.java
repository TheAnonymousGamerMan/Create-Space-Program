package com.spacemod.mixin;

import com.spacemod.worldgen.SphereSurface;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.placement.NoiseBasedCountPlacement;
import net.minecraft.world.level.levelgen.synth.PerlinSimplexNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Patch density (noise_based_count) on the sphere. */
@Mixin(NoiseBasedCountPlacement.class)
public abstract class NoiseBasedCountPlacementMixin {
    @Shadow @Final private double noiseFactor;

    @Redirect(method = "count", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/PerlinSimplexNoise;getValue(DDZ)D"))
    private double spacemod$sphere(PerlinSimplexNoise noise, double x, double z, boolean offsets, RandomSource random, BlockPos pos) {
        double v = SphereSurface.simplex(SphereSurface.BIOME_INFO, pos, 1.0 / noiseFactor);
        return Double.isNaN(v) ? noise.getValue(x, z, offsets) : v;
    }
}
