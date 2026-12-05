package com.spacemod.mixin;

import com.spacemod.planet.LocalSun;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Undead burn under the local Sun on round planets (Nov 29). Vanilla's Mob.isSunBurnTick asks
 * Level.isDay() and the light level, both from one world-wide clock: on a round planet zombies on
 * the night side burned while those under a noon Sun didn't. Here "day" is the Sun above the mob's
 * own horizon (LocalSun) and the light is the raw sky light there; the rest is vanilla's rule: open
 * sky, not wet, and a chance each tick that grows with the light.
 */
@Mixin(Mob.class)
public abstract class MobSunburnMixin {

    @Inject(method = "isSunBurnTick", at = @At("HEAD"), cancellable = true)
    private void spacemod$localSun(CallbackInfoReturnable<Boolean> cir) {
        Mob self = (Mob) (Object) this;
        Level level = self.level();
        if (level.isClientSide) return;
        Boolean day = LocalSun.isDayAt(level, self.getX(), self.getZ());
        if (day == null) return; // not a round planet: vanilla
        if (!day) {
            cir.setReturnValue(false);
            return;
        }
        BlockPos pos = BlockPos.containing(self.getX(), self.getEyeY(), self.getZ());
        int raw = Math.max(level.getBrightness(LightLayer.SKY, pos), level.getBrightness(LightLayer.BLOCK, pos));
        float f0 = raw / 15.0F;
        float f = Mth.lerp(level.dimensionType().ambientLight(), f0 / (4.0F - 3.0F * f0), 1.0F); // vanilla's brightness curve
        boolean wet = self.isInWaterRainOrBubble() || self.isInPowderSnow || self.wasInPowderSnow;
        cir.setReturnValue(f > 0.5F && self.getRandom().nextFloat() * 30.0F < (f - 0.4F) * 2.0F && !wet && level.canSeeSky(pos));
    }
}
