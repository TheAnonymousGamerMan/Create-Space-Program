package com.spacemod.mixin;

import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Skeletons aim at a target on another face where it is seen from their own face. */
@Mixin(AbstractSkeleton.class)
public abstract class SkeletonAimMixin {

    @Redirect(method = "performRangedAttack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getX()D"))
    private double spacemod$aimX(LivingEntity target) {
        AbstractSkeleton self = (AbstractSkeleton) (Object) this;
        double[] p = CrossFrame.seenFrom(self.level(), target.getX(), target.getZ(), self.getX(), self.getZ());
        return p == null ? target.getX() : p[0];
    }

    @Redirect(method = "performRangedAttack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getZ()D"))
    private double spacemod$aimZ(LivingEntity target) {
        AbstractSkeleton self = (AbstractSkeleton) (Object) this;
        double[] p = CrossFrame.seenFrom(self.level(), target.getX(), target.getZ(), self.getX(), self.getZ());
        return p == null ? target.getZ() : p[1];
    }
}
