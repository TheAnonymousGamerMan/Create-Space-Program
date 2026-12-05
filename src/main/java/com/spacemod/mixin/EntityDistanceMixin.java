package com.spacemod.mixin;

import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Server-side distances between things on different cube faces (or across the seam) measured in
 * one frame: on the flat plane they can be thousands of blocks apart while side by side on the
 * planet. Fixes mob targeting and follow range, creeper fuses, natural-spawn spacing, sound range
 * and everything else built on Entity.distanceTo / distanceToSqr. Same-face pairs are untouched.
 */
@Mixin(Entity.class)
public abstract class EntityDistanceMixin {

    private double spacemod$sqr(double x, double y, double z) {
        Entity self = (Entity) (Object) this;
        if (self.level().isClientSide()) return -1; // the client works in its own flat view already
        double[] p = CrossFrame.seenFrom(self.level(), x, z, self.getX(), self.getZ());
        if (p == null) return -1;
        double dx = self.getX() - p[0], dy = self.getY() - y, dz = self.getZ() - p[1];
        return dx * dx + dy * dy + dz * dz;
    }

    @Inject(method = "distanceToSqr(DDD)D", at = @At("HEAD"), cancellable = true)
    private void spacemod$pointSqr(double x, double y, double z, CallbackInfoReturnable<Double> cir) {
        double d = spacemod$sqr(x, y, z);
        if (d >= 0) cir.setReturnValue(d);
    }

    @Inject(method = "distanceToSqr(Lnet/minecraft/world/phys/Vec3;)D", at = @At("HEAD"), cancellable = true)
    private void spacemod$vecSqr(Vec3 v, CallbackInfoReturnable<Double> cir) {
        double d = spacemod$sqr(v.x, v.y, v.z);
        if (d >= 0) cir.setReturnValue(d);
    }

    @Inject(method = "distanceTo", at = @At("HEAD"), cancellable = true)
    private void spacemod$entity(Entity other, CallbackInfoReturnable<Float> cir) {
        double d = spacemod$sqr(other.getX(), other.getY(), other.getZ());
        if (d >= 0) cir.setReturnValue((float) Math.sqrt(d));
    }
}
