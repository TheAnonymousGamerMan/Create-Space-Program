package com.spacemod.mixin.client;

import com.spacemod.client.sky.LocalSky;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * On round planets the client's celestial angle and moon phase come from the local sky
 * (LocalSky): vanilla's sky colour, fog colour, star and cloud brightness, sunrise glow and the
 * client light-level darkening then follow the sun where you are. These override
 * LevelTimeAccess's defaults for the client world only; the server's world keeps vanilla time.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelSkyMixin {
    public float getTimeOfDay(float partialTick) {
        Float local = LocalSky.timeOfDay(partialTick);
        if (local != null) return local;
        ClientLevel self = (ClientLevel) (Object) this;
        return self.dimensionType().timeOfDay(self.getDayTime());
    }

    /**
     * Ambient particles (the Nether's ash and spores, Dec 6: "still seeing the ash" high in space
     * over the open Nether) and block sparkles only near the ground: vanilla makes them in the air
     * round you wherever the biome has them, and the Nether's roof used to keep you near them. On a
     * round planet more than 48 blocks above the ground under you, none.
     */
    @Inject(method = "animateTick", at = @At("HEAD"), cancellable = true)
    private void spacemod$noAshAloft(int x, int y, int z, CallbackInfo ci) {
        ClientLevel self = (ClientLevel) (Object) this;
        if (com.spacemod.planet.Planets.round(self.dimension()) == null) return;
        int ground = self.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z);
        if (y - ground > 48 || y > self.getMaxBuildHeight() + 16) ci.cancel();
    }

    public int getMoonPhase() {
        Integer local = LocalSky.moonPhase();
        if (local != null) return local;
        ClientLevel self = (ClientLevel) (Object) this;
        return self.dimensionType().moonPhase(self.getDayTime());
    }
}
