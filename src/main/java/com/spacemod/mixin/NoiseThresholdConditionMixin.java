package com.spacemod.mixin;

import com.spacemod.worldgen.SphereSurface;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Surface rule "noise_threshold" conditions (gravel, coarse dirt, stone patches...) on the sphere. */
@Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceRules$NoiseThresholdConditionSource$1NoiseThresholdCondition")
public abstract class NoiseThresholdConditionMixin {
    @Redirect(method = "compute", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/NormalNoise;getValue(DDD)D"))
    private double spacemod$sphere(NormalNoise n, double x, double y, double z) {
        return SphereSurface.normal(n, SphereSurface.current(), (int) x, (int) z, 1.0); // x, z are the block's ints
    }
}
