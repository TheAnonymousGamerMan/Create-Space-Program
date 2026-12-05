package com.spacemod.mixin.sable;

import com.spacemod.compat.SableAdapter;
import dev.ryanhcode.sable.util.LevelAccelerator;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Sable reads terrain for its physics straight from chunks. Past a turned cube edge (the unused
 * area of the flat layout) it now gets the real block across the edge, turned, so the part of a
 * ship hanging over an edge collides with the real land and builds there.
 */
@Mixin(value = LevelAccelerator.class, remap = false)
public abstract class LevelAcceleratorMixin {
    @Shadow @Final private Level level;

    @Inject(method = "getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"), cancellable = true)
    private void spacemod$realBlock(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        BlockState real = SableAdapter.physicsBlock(this.level, pos);
        if (real != null) cir.setReturnValue(real);
    }

    @Inject(method = "getBlockState(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"), cancellable = true)
    private void spacemod$realBlockInChunk(LevelChunk chunk, BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        BlockState real = SableAdapter.physicsBlock(this.level, pos);
        if (real != null) cir.setReturnValue(real);
    }
}
