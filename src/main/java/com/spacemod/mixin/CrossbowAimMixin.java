package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.CrossbowItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Crossbow mobs (pillagers, piglins) aim at a target over an edge where it is seen from their face. */
@Mixin(CrossbowItem.class)
public abstract class CrossbowAimMixin {
    @WrapOperation(method = "shootProjectile", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getX()D"))
    private double spacemod$aimX(LivingEntity e, Operation<Double> original, @Local(argsOnly = true, ordinal = 0) LivingEntity shooter) {
        return e == shooter ? original.call(e) : CrossFrame.aimX(shooter, e);
    }

    @WrapOperation(method = "shootProjectile", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getZ()D"))
    private double spacemod$aimZ(LivingEntity e, Operation<Double> original, @Local(argsOnly = true, ordinal = 0) LivingEntity shooter) {
        return e == shooter ? original.call(e) : CrossFrame.aimZ(shooter, e);
    }
}
