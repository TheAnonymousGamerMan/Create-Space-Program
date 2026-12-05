package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacemod.seam.CrossFrame;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ShulkerBullet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Shulker bullets steer block by block towards their target: use the target's position as seen
 * from the bullet's face, so they follow a target over an edge (they re-plan on crossing, see
 * PlanetWrapHandler).
 */
@Mixin(ShulkerBullet.class)
public abstract class ShulkerBulletMixin {

    @WrapOperation(method = "selectNextMoveDirection", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getX()D"))
    private double spacemod$targetX(Entity target, Operation<Double> original) {
        Entity self = (Entity) (Object) this;
        return target == self ? original.call(target) : CrossFrame.aimX(self, target);
    }

    @WrapOperation(method = "selectNextMoveDirection", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getZ()D"))
    private double spacemod$targetZ(Entity target, Operation<Double> original) {
        Entity self = (Entity) (Object) this;
        return target == self ? original.call(target) : CrossFrame.aimZ(self, target);
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;blockPosition()Lnet/minecraft/core/BlockPos;"))
    private BlockPos spacemod$targetBlock(Entity target, Operation<BlockPos> original) {
        Entity self = (Entity) (Object) this;
        BlockPos p = original.call(target);
        if (target == self || self.level().isClientSide()) return p;
        return BlockPos.containing(CrossFrame.aimX(self, target), target.getY(), CrossFrame.aimZ(self, target));
    }
}
