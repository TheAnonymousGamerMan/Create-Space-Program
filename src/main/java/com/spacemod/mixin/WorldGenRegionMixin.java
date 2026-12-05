package com.spacemod.mixin;

import com.spacemod.worldgen.EdgeDecoration;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Records decoration written into filler chunks (see EdgeDecoration). */
@Mixin(WorldGenRegion.class)
public abstract class WorldGenRegionMixin {
    @Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z", at = @At("HEAD"))
    private void spacemod$recordBlock(BlockPos pos, BlockState state, int flags, int recursionLeft, CallbackInfoReturnable<Boolean> cir) {
        EdgeDecoration.onSetBlock((WorldGenRegion) (Object) this, pos);
    }

    @Inject(method = "addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z", at = @At("HEAD"), cancellable = true)
    private void spacemod$recordEntity(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        EdgeDecoration.onAddEntity((WorldGenRegion) (Object) this, entity); // first: decoration's are re-made on the real face
        if (com.spacemod.seam.FillerMobs.refuse((WorldGenRegion) (Object) this, entity)) cir.setReturnValue(false);
    }
}
