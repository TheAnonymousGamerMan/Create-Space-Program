package com.spacemod.mixin;

import com.spacemod.seam.Alias;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Ground mobs first move their target onto the ground by reading the target's chunk directly.
 * Past a turned cube edge that chunk is unused filler, so a target on real ground over the edge
 * was dropped to whatever the filler had below. Read the real blocks over the edge instead.
 */
@Mixin(GroundPathNavigation.class)
public abstract class GroundPathNavigationMixin {

    @Redirect(method = "createPath(Lnet/minecraft/core/BlockPos;I)Lnet/minecraft/world/level/pathfinder/Path;",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState spacemod$realTargetBlock(LevelChunk chunk, BlockPos pos) {
        BlockState s = Alias.loadedBlock(chunk.getLevel(), pos);
        return s != null ? s : chunk.getBlockState(pos);
    }
}
