package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Being hurt knocks a mob away from the attacker, using attacker minus target position. Across a
 * turned edge or the seam those positions are on different faces (far apart on the plane), so
 * the push went the wrong way: use the attacker's position as seen from the target's face.
 */
@Mixin(LivingEntity.class)
public abstract class KnockbackMixin {

    @WrapOperation(method = "hurt", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;knockback(DDD)V"))
    private void spacemod$knockbackInOwnFrame(LivingEntity self, double strength, double x, double z, Operation<Void> original) {
        if (!self.level().isClientSide()) {
            double ax = self.getX() + x, az = self.getZ() + z; // the attacker (vanilla passes attacker - self)
            double[] d = CrossFrame.offset(self.level(), ax, az, self.getX(), self.getZ());
            x = d[0];
            z = d[1];
        }
        original.call(self, strength, x, z);
    }
}
