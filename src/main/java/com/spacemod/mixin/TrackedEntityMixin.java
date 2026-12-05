package com.spacemod.mixin;

import com.spacemod.seam.Cell;
import com.spacemod.seam.PlayerView;
import com.spacemod.seam.Seam;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Players see entities that are close in their view (across the seam, edges and corners). */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class TrackedEntityMixin {

    @Shadow
    @Final
    Entity entity;

    @Redirect(method = "updatePlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/phys/Vec3;subtract(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 spacemod$viewDistance(Vec3 playerPos, Vec3 entityPos, ServerPlayer player) {
        PlayerView v = Seam.existingView(player);
        if (v == null || !Seam.foldableZ(entityPos.z) || !Seam.foldableZ(playerPos.z)) return playerPos.subtract(entityPos);
        Cell c = v.primaryCell(entityPos.x, entityPos.z);
        if (c == null) return new Vec3(1.0e7, 0, 1.0e7); // not in their view
        double ex = c.clientX(v.atlas, entityPos.x, entityPos.z), ez = c.clientZ(v.atlas, entityPos.x, entityPos.z);
        return new Vec3(v.clientX - ex, playerPos.y - entityPos.y, v.clientZ - ez);
    }
}
