package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacemod.planet.LocalSun;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.UpdateActivityFromSchedule;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Villagers keep the local time (Nov 29): the schedule (work, meet, rest) is read at the time of
 * day where the villager stands (LocalSun.dayTime) instead of the world clock, so on the day side
 * of a round planet they work and on the night side they sleep.
 */
@Mixin(UpdateActivityFromSchedule.class)
public abstract class VillagerScheduleMixin {

    @WrapOperation(method = "*", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;getDayTime()J"))
    private static long spacemod$localTime(ServerLevel level, Operation<Long> original, @Local(argsOnly = true) LivingEntity entity) {
        return LocalSun.dayTime(level, entity.getX(), entity.getZ());
    }
}
