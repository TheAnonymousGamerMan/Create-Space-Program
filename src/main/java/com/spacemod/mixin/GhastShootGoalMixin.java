package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Ghast;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Ghasts aim fireballs at a target over an edge where it is seen from their face. */
@Mixin(targets = "net.minecraft.world.entity.monster.Ghast$GhastShootFireballGoal")
public abstract class GhastShootGoalMixin {
    @Shadow @Final private Ghast ghast;

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getX()D"))
    private double spacemod$aimX(LivingEntity target, Operation<Double> original) {
        return target == ghast ? original.call(target) : CrossFrame.aimX(ghast, target);
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getZ()D"))
    private double spacemod$aimZ(LivingEntity target, Operation<Double> original) {
        return target == ghast ? original.call(target) : CrossFrame.aimZ(ghast, target);
    }
}
