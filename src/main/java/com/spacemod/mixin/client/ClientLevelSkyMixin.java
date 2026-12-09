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

    /** The Nether's daytime sky: a dark ember red (Dec 8: "make the sky black or dark red in the nether instead of blue"). */
    public static final double NETHER_SKY_R = 0.30, NETHER_SKY_G = 0.055, NETHER_SKY_B = 0.035;

    /**
     * The Nether's sky (Dec 8, user: "make the sky black or dark red in the nether instead of
     * blue"): vanilla's Nether biomes carry the default blue sky colour (never shown before, under
     * the roof), so the open Nether had a blue day. Here the sky colour is a dark ember red, darkened
     * by the same daylight factor vanilla used (read off the blue it made: the biomes' blue channel is
     * 1.0), so it goes black at night; the fog's sky tint and our sky dome follow it.
     */
    @Inject(method = "getSkyColor", at = @At("RETURN"), cancellable = true)
    private void spacemod$netherSky(net.minecraft.world.phys.Vec3 pos, float partialTick,
                                    org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.world.phys.Vec3> cir) {
        ClientLevel self = (ClientLevel) (Object) this;
        if (!self.dimension().equals(net.minecraft.world.level.Level.NETHER)) return;
        net.minecraft.world.phys.Vec3 v = cir.getReturnValue();
        double day = Math.max(0, Math.min(1, v.z)); // vanilla's daylight factor (blue 1.0 times it)
        cir.setReturnValue(new net.minecraft.world.phys.Vec3(NETHER_SKY_R * day, NETHER_SKY_G * day, NETHER_SKY_B * day));
    }

    public int getMoonPhase() {
        Integer local = LocalSky.moonPhase();
        if (local != null) return local;
        ClientLevel self = (ClientLevel) (Object) this;
        return self.dimensionType().moonPhase(self.getDayTime());
    }
}
