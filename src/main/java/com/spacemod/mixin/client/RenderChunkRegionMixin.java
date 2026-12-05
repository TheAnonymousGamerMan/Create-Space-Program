package com.spacemod.mixin.client;

import com.spacemod.client.corner.GapMirror;
import net.minecraft.core.BlockPos;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Mesh building sees the real neighbours across a corner fan's glued edges (see GapMirror). */
@Mixin(RenderChunkRegion.class)
public abstract class RenderChunkRegionMixin {

    @Shadow
    @Final
    protected Level level;

    private LevelChunk spacemod$chunk(BlockPos p) {
        return level.getChunkSource().getChunk(p.getX() >> 4, p.getZ() >> 4, false);
    }

    @Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
    private void spacemod$gapBlock(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        GapMirror.Hit h = GapMirror.map(pos);
        if (h == null) return;
        LevelChunk c = spacemod$chunk(h.source());
        if (c != null) cir.setReturnValue(c.getBlockState(h.source()).rotate(h.rotation()));
    }

    @Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true)
    private void spacemod$gapFluid(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
        GapMirror.Hit h = GapMirror.map(pos);
        if (h == null) return;
        LevelChunk c = spacemod$chunk(h.source());
        if (c != null) cir.setReturnValue(c.getFluidState(h.source()));
    }

    // Overrides of BlockAndTintGetter's defaults: light for smooth lighting comes from the real neighbour too.
    public int getBrightness(LightLayer layer, BlockPos pos) {
        GapMirror.Hit h = GapMirror.map(pos);
        return level.getBrightness(layer, h == null ? pos : h.source());
    }

    public int getRawBrightness(BlockPos pos, int amount) {
        GapMirror.Hit h = GapMirror.map(pos);
        return level.getRawBrightness(h == null ? pos : h.source(), amount);
    }
}
