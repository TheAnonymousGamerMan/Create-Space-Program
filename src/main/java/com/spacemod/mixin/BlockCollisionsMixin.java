package com.spacemod.mixin;

import com.spacemod.planet.Atlas;
import com.spacemod.seam.Alias;
import com.spacemod.seam.AliasGetter;
import com.spacemod.seam.PlayerView;
import com.spacemod.seam.Seam;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Entities collide with the real blocks across turned cube edges; players with what they see. */
@Mixin(BlockCollisions.class)
public abstract class BlockCollisionsMixin {

    @Shadow
    @Final
    private CollisionContext context;

    @Redirect(method = "getChunk", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/CollisionGetter;getChunkForCollisions(II)Lnet/minecraft/world/level/BlockGetter;"))
    private BlockGetter spacemod$aliasChunk(CollisionGetter getter, int chunkX, int chunkZ) {
        BlockGetter g = getter.getChunkForCollisions(chunkX, chunkZ);
        if (!(getter instanceof ServerLevel level)) return g;
        Atlas a = Alias.atlas(level);
        if (a == null || !Alias.unusedChunk(a, chunkX, chunkZ)) return g;
        Entity e = context instanceof EntityCollisionContext ec ? ec.getEntity() : null;
        PlayerView v = e instanceof ServerPlayer sp ? Seam.existingView(sp) : null;
        return new AliasGetter(level, a, v);
    }
}
