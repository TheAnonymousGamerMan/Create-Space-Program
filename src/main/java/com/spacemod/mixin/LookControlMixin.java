package com.spacemod.mixin;

import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.control.LookControl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Mobs look at something on another face where it is seen from their own face. */
@Mixin(LookControl.class)
public abstract class LookControlMixin {

    @Shadow
    @Final
    protected Mob mob;

    @Shadow
    public abstract void setLookAt(double x, double y, double z, float deltaYaw, float deltaPitch);

    @Shadow
    public abstract void setLookAt(double x, double y, double z);

    private static double spacemod$wantedY(Entity e) {
        return e instanceof LivingEntity ? e.getEyeY() : (e.getBoundingBox().minY + e.getBoundingBox().maxY) / 2.0;
    }

    @Inject(method = "setLookAt(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    private void spacemod$look(Entity e, CallbackInfo ci) {
        if (mob.level().isClientSide()) return;
        double[] p = CrossFrame.seenFrom(mob.level(), e.getX(), e.getZ(), mob.getX(), mob.getZ());
        if (p == null) return;
        setLookAt(p[0], spacemod$wantedY(e), p[1]);
        ci.cancel();
    }

    @Inject(method = "setLookAt(Lnet/minecraft/world/entity/Entity;FF)V", at = @At("HEAD"), cancellable = true)
    private void spacemod$lookTurn(Entity e, float deltaYaw, float deltaPitch, CallbackInfo ci) {
        if (mob.level().isClientSide()) return;
        double[] p = CrossFrame.seenFrom(mob.level(), e.getX(), e.getZ(), mob.getX(), mob.getZ());
        if (p == null) return;
        setLookAt(p[0], spacemod$wantedY(e), p[1], deltaYaw, deltaPitch);
        ci.cancel();
    }
}
