package com.spacemod.mixin;

import com.spacemod.worldgen.PlanetDensityFunctions;
import com.spacemod.worldgen.PlanetSurface;
import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells a planet world's SurfaceSystem its circumference, so surface patches follow the sphere. */
@Mixin(RandomState.class)
public abstract class RandomStateMixin {
    @Shadow @Final private SurfaceSystem surfaceSystem;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void spacemod$planetSurface(NoiseGeneratorSettings settings, HolderGetter<NormalNoise.NoiseParameters> noises,
                                        long seed, CallbackInfo ci) {
        int c = PlanetDensityFunctions.circumference(settings);
        if (c > 0) ((PlanetSurface) surfaceSystem).spacemod$setCircumference(c);
    }
}
