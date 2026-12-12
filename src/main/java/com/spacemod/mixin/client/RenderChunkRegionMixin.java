package com.spacemod.mixin.client;

import com.spacemod.client.corner.GapMirror;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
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

/** Mesh building sees the real neighbours across a corner fan's glued edges (see GapMirror). */
@Mixin(RenderChunkRegion.class)
public abstract class RenderChunkRegionMixin {

    @Shadow
    @Final
    protected Level level;

    private LevelChunk spacemod$chunk(BlockPos p) {
        return level.getChunkSource().getChunk(p.getX() >> 4, p.getZ() >> 4, false);
    }

    // Keep ordinary snapshot reads free of cancellable callback allocations.
    @ModifyReturnValue(method = "getBlockState", at = @At("RETURN"))
    private BlockState spacemod$gapBlock(BlockState original, BlockPos pos) {
        GapMirror.Hit h = GapMirror.map(pos);
        if (h == null) return original;
        LevelChunk c = spacemod$chunk(h.source());
        return c == null ? original : c.getBlockState(h.source()).rotate(h.rotation());
    }

    @ModifyReturnValue(method = "getFluidState", at = @At("RETURN"))
    private FluidState spacemod$gapFluid(FluidState original, BlockPos pos) {
        GapMirror.Hit h = GapMirror.map(pos);
        if (h == null) return original;
        LevelChunk c = spacemod$chunk(h.source());
        return c == null ? original : c.getFluidState(h.source());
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
