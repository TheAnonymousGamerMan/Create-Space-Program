package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.breeze.Breeze;
import net.minecraft.world.entity.monster.breeze.Shoot;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Breezes face and shoot wind charges at a target over an edge where it is seen from their face. */
@Mixin(Shoot.class)
public abstract class BreezeShootMixin {

    @WrapOperation(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/monster/breeze/Breeze;J)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getX()D"))
    private double spacemod$aimX(LivingEntity target, Operation<Double> original, @Local(argsOnly = true) Breeze owner) {
        return target == owner ? original.call(target) : CrossFrame.aimX(owner, target);
    }

    @WrapOperation(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/monster/breeze/Breeze;J)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getZ()D"))
    private double spacemod$aimZ(LivingEntity target, Operation<Double> original, @Local(argsOnly = true) Breeze owner) {
        return target == owner ? original.call(target) : CrossFrame.aimZ(owner, target);
    }

    @WrapOperation(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/monster/breeze/Breeze;J)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;position()Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 spacemod$lookAt(LivingEntity target, Operation<Vec3> original, @Local(argsOnly = true) Breeze owner) {
        Vec3 p = original.call(target);
        return target == owner ? p : new Vec3(CrossFrame.aimX(owner, target), p.y, CrossFrame.aimZ(owner, target));
    }

    /** Shooting only happens when facing the target: compare with where it is seen. */
    @WrapOperation(method = "isFacingTarget", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;position()Lnet/minecraft/world/phys/Vec3;"))
    private static Vec3 spacemod$facing(LivingEntity target, Operation<Vec3> original, @Local(argsOnly = true) Breeze breeze) {
        Vec3 p = original.call(target);
        return new Vec3(CrossFrame.aimX(breeze, target), p.y, CrossFrame.aimZ(breeze, target));
    }
}
