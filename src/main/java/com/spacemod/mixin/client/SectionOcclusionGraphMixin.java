package com.spacemod.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacemod.client.corner.CornerOcclusion;
import com.spacemod.client.corner.CornerRender;
import com.spacemod.client.corner.EmptySection;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.Redirect;
import com.spacemod.client.globe.Curvature;
import com.spacemod.planet.CornerFan;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Vanilla skips terrain sections more than the render distance (in blocks) above or below the
 * camera, so climbing higher than that over the ground left nothing drawn (C: 0/... in F3) and the
 * curved terrain (Curvature) could never reach the globe. On a round planet with curvature on, the
 * vertical limit reaches down to the bottom of the world below the camera; the horizontal render
 * distance is unchanged.
 */
@Mixin(SectionOcclusionGraph.class)
public abstract class SectionOcclusionGraphMixin {
    @Shadow @Final private AtomicBoolean needsFrustumUpdate;
    @Unique private static final AABB spacemod$empty = new AABB(0, 0, 0, 0, 0, 0);
    @Unique private double spacemod$lastX, spacemod$lastY, spacemod$lastZ;
    @Unique private boolean spacemod$moving;
    // Only filter the final draw list. Keep graph connectivity through air.
    @Redirect(method = "addSectionsInFrustum", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;getBoundingBox()Lnet/minecraft/world/phys/AABB;"))
    private AABB spacemod$drawableBounds(RenderSection section) {
        if (spacemod$moving && !section.isDirty() && EmptySection.canSkip(section.getCompiled())) {
            ((EmptySection) section).spacemod$watch(needsFrustumUpdate);
            if (!section.isDirty() && EmptySection.canSkip(section.getCompiled())) return spacemod$empty;
        }
        return section.getBoundingBox();
    }

    @Redirect(method = "addSectionsInFrustum", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/culling/Frustum;isVisible(Lnet/minecraft/world/phys/AABB;)Z"))
    private boolean spacemod$visible(Frustum frustum, AABB bounds) {
        return bounds != spacemod$empty && frustum.isVisible(bounds);
    }

    @Inject(method = "addSectionsInFrustum", at = @At("HEAD"))
    private void spacemod$beginScan(CallbackInfo ci) {
        // When only the viewing angle changes, preserving traversal order lets
        // the projection cache reuse the previous scan even as builds finish.
        spacemod$moving = Curvature.on() && (spacemod$lastX != CornerRender.camX
                || spacemod$lastY != CornerRender.camY || spacemod$lastZ != CornerRender.camZ);
        spacemod$lastX = CornerRender.camX;
        spacemod$lastY = CornerRender.camY;
        spacemod$lastZ = CornerRender.camZ;
        if (Curvature.on()) Curvature.beginSectionScan(spacemod$moving);
    }

    @Inject(method = "addSectionsInFrustum", at = @At("RETURN"))
    private void spacemod$endScan(CallbackInfo ci) {
        if (Curvature.on()) Curvature.endSectionScan();
    }

    @Shadow public abstract void invalidate();
    @Unique private volatile CornerFan.View spacemod$corner;
    @Unique private boolean spacemod$fanActive;

    // Scope the change to this graph. Vanilla's direction and straight-ray
    // tests are invalid across a fan. Respect spectator/debug culling opt-outs.
    @ModifyVariable(method = "update", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private boolean spacemod$selectOcclusion(boolean smartCull) {
        CornerFan.View view = CornerRender.active ? CornerRender.view : null;
        boolean active = view != null;
        CornerFan.View next = smartCull && CornerOcclusion.enabled() ? view : null;
        CornerFan.View old = spacemod$corner;
        if (spacemod$fanActive != active || (old == null) != (next == null)
                || (old != null && next != null && (old.apexX() != next.apexX() || old.apexZ() != next.apexZ()
                || old.gapX() != next.gapX() || old.gapZ() != next.gapZ()))) {
            spacemod$fanActive = active;
            spacemod$corner = next;
            invalidate();
        }
        return smartCull && !active;
    }

    @ModifyReturnValue(method = "getRelativeFrom", at = @At("RETURN"))
    private RenderSection spacemod$cornerNeighbor(RenderSection neighbor, BlockPos camera,
                                                  RenderSection source, Direction exit) {
        CornerFan.View view = spacemod$corner;
        if (view == null || neighbor == null) return neighbor;
        BlockPos to = neighbor.getOrigin();
        if (CornerOcclusion.hidden(view, to.getX(), to.getZ())) return null;
        BlockPos from = source.getOrigin();
        if (CornerOcclusion.protectedSection(view, from.getX(), from.getY(), from.getZ(),
                camera.getX(), camera.getY(), camera.getZ())) return neighbor;
        return CornerOcclusion.canExit(source.getCompiled(), exit) ? neighbor : null;
    }

    @ModifyExpressionValue(method = "getRelativeFrom", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ViewArea;getViewDistance()I"))
    private int spacemod$reachTheGround(int viewDistance, @Local(argsOnly = true) BlockPos camera) {
        int below = Curvature.verticalReachSections(camera.getY());
        return Math.max(viewDistance, below);
    }
}
