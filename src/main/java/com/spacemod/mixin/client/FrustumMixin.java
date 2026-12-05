package com.spacemod.mixin.client;

import com.spacemod.client.corner.CornerRender;
import com.spacemod.planet.CornerFan;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Near a corner, land behind it is drawn turned around the corner (see CornerFan): test where a
 * box is drawn, not where it is. Boxes wholly in the gap quadrant are never drawn.
 */
@Mixin(Frustum.class)
public abstract class FrustumMixin {

    @Shadow
    private boolean cubeInFrustum(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        throw new AssertionError();
    }

    @Inject(method = "isVisible", at = @At("HEAD"), cancellable = true)
    private void spacemod$drawnBox(AABB aabb, CallbackInfoReturnable<Boolean> cir) {
        CornerFan.View v = CornerRender.active ? CornerRender.view : null;
        boolean curve = com.spacemod.client.globe.Curvature.on();
        if (v == null && !curve) return;
        AABB drawn = v == null ? aabb : CornerRender.drawnBox(v, aabb);
        // the planet's curve (Curvature) moves far terrain down into view: cull where it is drawn
        if (drawn != null && curve) drawn = com.spacemod.client.globe.Curvature.drawnBox(drawn, CornerRender.camX, CornerRender.camY, CornerRender.camZ);
        cir.setReturnValue(drawn != null && cubeInFrustum(drawn.minX, drawn.minY, drawn.minZ, drawn.maxX, drawn.maxY, drawn.maxZ));
    }
}
