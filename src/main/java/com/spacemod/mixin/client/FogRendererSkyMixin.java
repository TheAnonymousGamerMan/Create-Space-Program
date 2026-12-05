package com.spacemod.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacemod.client.sky.LocalSky;
import net.minecraft.client.renderer.FogRenderer;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vanilla tints the fog (the sky near the horizon) with the sunrise/sunset colour when you look
 * towards +X or -X, assuming the sun always rises due east and sets due west. On a round planet
 * the sun can be anywhere around the horizon (e.g. circling it near a pole), so the tint follows
 * the real horizontal direction of the sun (LocalSky) instead.
 */
@Mixin(FogRenderer.class)
public abstract class FogRendererSkyMixin {
    @WrapOperation(method = "setupColor", at = @At(value = "INVOKE", target = "Lorg/joml/Vector3f;dot(Lorg/joml/Vector3fc;)F"))
    private static float spacemod$tintTowardsTheSun(Vector3f sunSide, Vector3fc look, Operation<Float> original) {
        double[] h = LocalSky.sunHorizontal();
        if (h == null) return original.call(sunSide, look);
        return (float) (look.x() * h[0] + look.z() * h[1]);
    }
}
