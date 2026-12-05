package com.spacemod.mixin;

import com.spacemod.planet.LocalSun;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Light levels under the local Sun (Nov 29). LevelReader.getMaxLocalRawBrightness(pos) takes the
 * level's one sky darkening, from vanilla's world clock: on a round planet monsters spawned in the
 * open under a noon Sun (and spiders, endermen etc. read day and night wrong) wherever the world
 * clock said night. On the server Level now answers with the darkening at that place (LocalSun);
 * the client's sky clock is already local (LocalSky), and off round planets it is vanilla's.
 */
@Mixin(Level.class)
public abstract class LevelLocalLightMixin {

    /** Overrides LevelReader's default method in Level (and so in ServerLevel). */
    public int getMaxLocalRawBrightness(BlockPos pos) {
        Level self = (Level) (Object) this;
        int darken = self.isClientSide ? self.getSkyDarken() : LocalSun.skyDarken(self, pos.getX() + 0.5, pos.getZ() + 0.5);
        return self.getMaxLocalRawBrightness(pos, darken);
    }
}
