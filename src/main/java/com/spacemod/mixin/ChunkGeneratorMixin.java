package com.spacemod.mixin;

import com.spacemod.worldgen.EdgeDecoration;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Decoration across turned edges (see EdgeDecoration). */
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {
    @Inject(method = "applyBiomeDecoration", at = @At("HEAD"))
    private void spacemod$beginDecoration(WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager, CallbackInfo ci) {
        EdgeDecoration.begin(level);
    }

    @Inject(method = "applyBiomeDecoration", at = @At("RETURN"))
    private void spacemod$finishDecoration(WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager, CallbackInfo ci) {
        EdgeDecoration.finish(level);
    }

    /** Filler chunks grow no features of their own (structure pieces from real faces still place). */
    @Redirect(method = "applyBiomeDecoration", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;placeWithBiomeCheck(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean spacemod$noFillerFeatures(PlacedFeature feature, WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos pos) {
        return !EdgeDecoration.isFillerDecoration(level) && feature.placeWithBiomeCheck(level, generator, random, pos);
    }

    /** No structure starts in filler chunks. */
    @Inject(method = "createStructures", at = @At("HEAD"), cancellable = true)
    private void spacemod$noFillerStructures(RegistryAccess registryAccess, ChunkGeneratorStructureState structureState,
                                             StructureManager structureManager, ChunkAccess chunk,
                                             StructureTemplateManager templates, CallbackInfo ci) {
        if (EdgeDecoration.isFillerChunk(((StructureManagerAccessor) structureManager).spacemod$level(), chunk.getPos())) ci.cancel();
    }
}
