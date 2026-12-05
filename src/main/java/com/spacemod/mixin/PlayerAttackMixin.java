package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Attack knockback pushes along the attacker's facing, which is in the attacker's face frame:
 * turn it into the target's frame when the target is across a turned edge or the seam.
 */
@Mixin(Player.class)
public abstract class PlayerAttackMixin {

    @WrapOperation(method = "attack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;knockback(DDD)V"))
    private void spacemod$attackKnockback(LivingEntity target, double strength, double x, double z, Operation<Void> original) {
        Player self = (Player) (Object) this;
        if (!self.level().isClientSide()) {
            double[] d = CrossFrame.turn(self.level(), self.getX(), self.getZ(), target.getX(), target.getZ(), x, z);
            x = d[0];
            z = d[1];
        }
        original.call(target, strength, x, z);
    }

    @WrapOperation(method = "attack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;push(DDD)V"))
    private void spacemod$attackPush(Entity target, double x, double y, double z, Operation<Void> original) {
        Player self = (Player) (Object) this;
        if (!self.level().isClientSide()) {
            double[] d = CrossFrame.turn(self.level(), self.getX(), self.getZ(), target.getX(), target.getZ(), x, z);
            x = d[0];
            z = d[1];
        }
        original.call(target, x, y, z);
    }
}
