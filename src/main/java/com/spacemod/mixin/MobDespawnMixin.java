package com.spacemod.mixin;

import com.spacemod.seam.CrossFrame;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Despawning measured along the planet. Vanilla measures the distance to the nearest player on
 * the flat plane, where a mob just over a turned edge (or the seam) from the player can be
 * thousands of blocks away: it despawned at once (mobs vanishing as they crossed, spawn-egg mobs
 * never appearing) and nearby mobs there counted as idle far-away ones.
 */
@Mixin(Mob.class)
public abstract class MobDespawnMixin {

    @Redirect(method = "checkDespawn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getNearestPlayer(Lnet/minecraft/world/entity/Entity;D)Lnet/minecraft/world/entity/player/Player;"))
    private Player spacemod$nearestOnPlanet(Level level, Entity self, double distance) {
        Player p = CrossFrame.nearestPlayer(level, self.getX(), self.getY(), self.getZ());
        return p != null ? p : level.getNearestPlayer(self, distance);
    }

    @Redirect(method = "checkDespawn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;distanceToSqr(Lnet/minecraft/world/entity/Entity;)D"))
    private double spacemod$distanceOnPlanet(Entity player, Entity self) {
        return CrossFrame.distanceSqr(self.level(), player.getX(), player.getY(), player.getZ(), self.getX(), self.getY(), self.getZ());
    }
}
