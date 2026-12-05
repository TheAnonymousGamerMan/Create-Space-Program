package com.spacemod.mixin;

import net.minecraft.core.Direction;
import net.minecraft.world.entity.projectile.ShulkerBullet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import javax.annotation.Nullable;

@Mixin(ShulkerBullet.class)
public interface ShulkerBulletInvoker {
    @Invoker("selectNextMoveDirection")
    void spacemod$selectNextMoveDirection(@Nullable Direction.Axis axis);
}
