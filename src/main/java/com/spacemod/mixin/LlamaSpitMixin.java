package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.horse.Llama;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Llamas spit at a target over an edge where it is seen from their face. */
@Mixin(Llama.class)
public abstract class LlamaSpitMixin {
    @WrapOperation(method = "spit", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getX()D"))
    private double spacemod$aimX(LivingEntity target, Operation<Double> original) {
        Entity self = (Entity) (Object) this;
        return target == self ? original.call(target) : CrossFrame.aimX(self, target);
    }

    @WrapOperation(method = "spit", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getZ()D"))
    private double spacemod$aimZ(LivingEntity target, Operation<Double> original) {
        Entity self = (Entity) (Object) this;
        return target == self ? original.call(target) : CrossFrame.aimZ(self, target);
    }
}
