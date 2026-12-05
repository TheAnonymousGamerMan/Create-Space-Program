package com.spacemod.mixin;

import com.spacemod.seam.Alias;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Mob pathfinding reads a snapshot of chunks, not the level, so past a turned cube edge it saw
 * the unused filler terrain. Answer with the real blocks over the edge instead (turned into this
 * frame), as long as their chunk is loaded. The mob then walks into the unused area and is moved
 * onto the real face (PlanetWrapHandler), where it plans again.
 */
@Mixin(PathNavigationRegion.class)
public abstract class PathNavigationRegionMixin {

    @Shadow
    @Final
    protected Level level;

    @Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
    private void spacemod$realBlock(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        BlockState s = Alias.loadedBlock(level, pos);
        if (s != null) cir.setReturnValue(s);
    }

    @Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true)
    private void spacemod$realFluid(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
        FluidState f = Alias.loadedFluid(level, pos);
        if (f != null) cir.setReturnValue(f);
    }
}
