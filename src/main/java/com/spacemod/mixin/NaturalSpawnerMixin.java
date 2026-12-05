package com.spacemod.mixin;

import com.spacemod.planet.Atlas;
import com.spacemod.seam.Alias;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** No mobs spawn in the unused areas of the plane (nobody can see them; they are not real land). */
@Mixin(NaturalSpawner.class)
public abstract class NaturalSpawnerMixin {

    @Inject(method = "spawnForChunk", at = @At("HEAD"), cancellable = true)
    private static void spacemod$noSpawnInUnused(ServerLevel level, LevelChunk chunk, NaturalSpawner.SpawnState state,
                                                boolean friendlies, boolean monsters, boolean despawn, CallbackInfo ci) {
        Atlas a = Alias.atlas(level);
        if (a != null && Alias.unusedChunk(a, chunk.getPos().x, chunk.getPos().z)) ci.cancel();
    }
}
