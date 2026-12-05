package com.spacemod.mixin;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.seam.Alias;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * No structure starts off the planet: in the unused area of the flat layout (filler chunks never
 * start structures anyway) or past the east-west seam (a repeat of land already checked).
 * Answering at once keeps /locate and structure lookups from computing terrain heights over the
 * whole flat plane, which on a round planet made a /locate for a rare structure run for minutes.
 */
@Mixin(StructureCheck.class)
public abstract class StructureCheckMixin {
    @Shadow @Final private ResourceKey<Level> dimension;

    @Inject(method = "checkStart", at = @At("HEAD"), cancellable = true)
    private void spacemod$onlyOnPlanet(ChunkPos pos, Structure structure, StructurePlacement placement, boolean skipKnown,
                                       CallbackInfoReturnable<StructureCheckResult> cir) {
        Planet planet = Planets.round(this.dimension);
        if (planet == null) return;
        Atlas atlas = Atlas.of(planet.circumference());
        if (atlas.toCanonicalChunkX(pos.x) != pos.x || Alias.unusedChunk(atlas, pos.x, pos.z)) {
            cir.setReturnValue(StructureCheckResult.START_NOT_PRESENT);
        }
    }
}
