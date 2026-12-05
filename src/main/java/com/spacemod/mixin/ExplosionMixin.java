package com.spacemod.mixin;

import com.spacemod.seam.CrossExplosion;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Explosions also hurt and push entities over a turned edge (see CrossExplosion). */
@Mixin(Explosion.class)
public abstract class ExplosionMixin {
    @Shadow @Final private Level level;
    @Shadow @Final private double x;
    @Shadow @Final private double y;
    @Shadow @Final private double z;
    @Shadow @Final private Entity source;
    @Shadow @Final private float radius;
    @Shadow @Final private ExplosionDamageCalculator damageCalculator;
    @Shadow @Final private net.minecraft.world.damagesource.DamageSource damageSource;

    @Inject(method = "explode", at = @At("TAIL"))
    private void spacemod$acrossEdges(CallbackInfo ci) {
        CrossExplosion.apply((Explosion) (Object) this, level, x, y, z, radius, source, damageCalculator, damageSource);
    }
}
