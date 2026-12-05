package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The wither flies towards, turns its side heads to, and shoots skulls at a target over an edge
 * where it is seen from the wither's face.
 */
@Mixin(WitherBoss.class)
public abstract class WitherAimMixin {

    @WrapOperation(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getX()D"))
    private double spacemod$followX(Entity target, Operation<Double> original) {
        Entity self = (Entity) (Object) this;
        return target == self ? original.call(target) : CrossFrame.aimX(self, target);
    }

    @WrapOperation(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getZ()D"))
    private double spacemod$followZ(Entity target, Operation<Double> original) {
        Entity self = (Entity) (Object) this;
        return target == self ? original.call(target) : CrossFrame.aimZ(self, target);
    }

    @WrapOperation(method = "performRangedAttack(ILnet/minecraft/world/entity/LivingEntity;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getX()D"))
    private double spacemod$aimX(LivingEntity target, Operation<Double> original) {
        Entity self = (Entity) (Object) this;
        return target == self ? original.call(target) : CrossFrame.aimX(self, target);
    }

    @WrapOperation(method = "performRangedAttack(ILnet/minecraft/world/entity/LivingEntity;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getZ()D"))
    private double spacemod$aimZ(LivingEntity target, Operation<Double> original) {
        Entity self = (Entity) (Object) this;
        return target == self ? original.call(target) : CrossFrame.aimZ(self, target);
    }
}
