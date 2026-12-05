package com.spacemod.mixin;

import com.spacemod.planet.Planets;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.PhantomSpawner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Phantoms under the local night (Nov 29). Vanilla stops the whole spawner while the world clock's
 * sky is light (getSkyDarken() < 5), then checks each player. On a round planet the first check is
 * passed and each player's own place decides: it must be dark there (local darkening 5 or more), as
 * well as open to the sky. NeoForge moved that per-player check into PlayerSpawnPhantomsEvent, so
 * the local-night part is in LocalBeds.onPhantoms.
 */
@Mixin(PhantomSpawner.class)
public abstract class PhantomSpawnerMixin {

    @Redirect(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;getSkyDarken()I"))
    private int spacemod$anyNight(ServerLevel level) {
        return Planets.round(level.dimension()) != null ? 15 : level.getSkyDarken();
    }
}
