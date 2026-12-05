package com.spacemod.mixin;

import com.spacemod.worldgen.EdgeCarving;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Caves and ravines across the planet's edges (see EdgeCarving). */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseBasedChunkGeneratorMixin {
    @Redirect(method = "applyCarvers", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/WorldgenRandom;setLargeFeatureSeed(JII)V"))
    private void spacemod$seed(WorldgenRandom random, long seed, int x, int z,
                               WorldGenRegion level, long worldSeed, RandomState state, BiomeManager biomes,
                               StructureManager structures, ChunkAccess chunk, GenerationStep.Carving step) {
        EdgeCarving.seed(random, seed, x, z, level);
    }

    @Redirect(method = "applyCarvers", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/carver/ConfiguredWorldCarver;isStartChunk(Lnet/minecraft/util/RandomSource;)Z"))
    private boolean spacemod$start(ConfiguredWorldCarver<?> carver, RandomSource random) {
        return EdgeCarving.isStart(carver, (WorldgenRandom) random);
    }

    @Inject(method = "applyCarvers", at = @At("RETURN"))
    private void spacemod$acrossEdges(WorldGenRegion level, long seed, RandomState state, BiomeManager biomes,
                                      StructureManager structures, ChunkAccess chunk, GenerationStep.Carving step, CallbackInfo ci) {
        EdgeCarving.carveAcrossEdges((NoiseBasedChunkGenerator) (Object) this, level, seed, state, biomes, chunk, step);
    }
}
