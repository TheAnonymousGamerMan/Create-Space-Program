package com.spacemod.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacemod.client.globe.Curvature;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vanilla skips terrain sections more than the render distance (in blocks) above or below the
 * camera, so climbing higher than that over the ground left nothing drawn (C: 0/... in F3) and the
 * curved terrain (Curvature) could never reach the globe. On a round planet with curvature on, the
 * vertical limit reaches down to the bottom of the world below the camera; the horizontal render
 * distance is unchanged.
 */
@Mixin(SectionOcclusionGraph.class)
public abstract class SectionOcclusionGraphMixin {
    @ModifyExpressionValue(method = "getRelativeFrom", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ViewArea;getViewDistance()I"))
    private int spacemod$reachTheGround(int viewDistance, @Local(argsOnly = true) BlockPos camera) {
        int below = Curvature.verticalReachSections(camera.getY());
        return Math.max(viewDistance, below);
    }
}
