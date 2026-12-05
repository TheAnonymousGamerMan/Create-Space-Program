package com.spacemod.mixin;

import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Melee reach between a mob and a target on another face: compare boxes in the mob's frame. */
@Mixin(Mob.class)
public abstract class MobCombatMixin {

    @Shadow
    protected abstract AABB getAttackBoundingBox();

    @Inject(method = "isWithinMeleeAttackRange", at = @At("HEAD"), cancellable = true)
    private void spacemod$meleeAcross(LivingEntity target, CallbackInfoReturnable<Boolean> cir) {
        Mob self = (Mob) (Object) this;
        if (self.level().isClientSide()) return;
        double[] p = CrossFrame.seenFrom(self.level(), target.getX(), target.getZ(), self.getX(), self.getZ());
        if (p == null) return;
        AABB box = target.getHitbox().move(p[0] - target.getX(), 0, p[1] - target.getZ());
        cir.setReturnValue(getAttackBoundingBox().intersects(box));
    }
}
