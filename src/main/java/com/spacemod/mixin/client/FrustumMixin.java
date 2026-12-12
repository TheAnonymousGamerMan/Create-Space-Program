package com.spacemod.mixin.client;

import com.spacemod.client.corner.CornerRender;
import com.spacemod.client.globe.Curvature;
import com.spacemod.planet.CornerFan;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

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

    // Keep NeoForge's infinite-box shortcut and avoid a cancellable callback
    // object for each of the tens of thousands of section tests per scan.
    @Redirect(method = "isVisible", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/culling/Frustum;cubeInFrustum(DDDDDD)Z"))
    private boolean spacemod$drawnBox(Frustum self, double x0, double y0, double z0,
                                     double x1, double y1, double z1, AABB aabb) {
        CornerFan.View v = CornerRender.active ? CornerRender.view : null;
        boolean curve = Curvature.on();
        if (!curve) {
            if (v == null) return cubeInFrustum(x0, y0, z0, x1, y1, z1);
            AABB flat = CornerRender.columnFootprint(v, aabb);
            return flat != null && cubeInFrustum(flat.minX, y0, flat.minZ, flat.maxX, y1, flat.maxZ);
        }
        if (Curvature.isSection(aabb)) {
            var box = Curvature.sectionBounds(aabb, v, CornerRender.camX, CornerRender.camY, CornerRender.camZ);
            return box != null && cubeInFrustum(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
        }
        AABB drawn = Curvature.visibleBounds(aabb, v,
                CornerRender.camX, CornerRender.camY, CornerRender.camZ);
        return drawn != null && cubeInFrustum(drawn.minX, drawn.minY, drawn.minZ, drawn.maxX, drawn.maxY, drawn.maxZ);
    }
}
