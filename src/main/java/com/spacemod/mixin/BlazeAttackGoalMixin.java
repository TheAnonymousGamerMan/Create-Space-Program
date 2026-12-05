package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Blaze;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Blazes aim fireballs and fly towards a target over an edge where it is seen from their face. */
@Mixin(targets = "net.minecraft.world.entity.monster.Blaze$BlazeAttackGoal")
public abstract class BlazeAttackGoalMixin {
    @Shadow @Final private Blaze blaze;

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getX()D"))
    private double spacemod$aimX(LivingEntity target, Operation<Double> original) {
        return target == blaze ? original.call(target) : CrossFrame.aimX(blaze, target);
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getZ()D"))
    private double spacemod$aimZ(LivingEntity target, Operation<Double> original) {
        return target == blaze ? original.call(target) : CrossFrame.aimZ(blaze, target);
    }
}
