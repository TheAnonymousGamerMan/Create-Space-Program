package com.spacemod.mixin.client;

import com.spacemod.client.corner.CornerRender;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Works out the corner fan for this frame; only draws inside renderLevel are bent. */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void spacemod$fanBegin(DeltaTracker deltaTracker, boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer,
                                   LightTexture lightTexture, Matrix4f frustumMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
        CornerRender.beginFrame(camera, frustumMatrix, projectionMatrix);
    }

    @Inject(method = "blockChanged", at = @At("HEAD"))
    private void spacemod$fanBlockChanged(net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos,
                                          net.minecraft.world.level.block.state.BlockState oldState,
                                          net.minecraft.world.level.block.state.BlockState newState, int flags, CallbackInfo ci) {
        CornerRender.blockChanged(pos);
    }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void spacemod$fanEnd(CallbackInfo ci) {
        CornerRender.endFrame();
    }

    /**
     * Above the cloud layer with the globe showing, the flat cloud plane would lie between you
     * and the planet (drawn over it as dark squares): skip it there.
     */
    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
    private void spacemod$noCloudsUnderOrbit(com.mojang.blaze3d.vertex.PoseStack poseStack, Matrix4f frustumMatrix, Matrix4f projectionMatrix,
                                             float partialTick, double camX, double camY, double camZ, CallbackInfo ci) {
        // planets with weather: the weather clouds instead of vanilla's flat ones (CloudRenderer)
        if (com.spacemod.client.weather.CloudRenderer.render(poseStack, frustumMatrix, projectionMatrix, partialTick, camX, camY, camZ)) {
            ci.cancel();
            return;
        }
        if (com.spacemod.client.globe.GlobeRenderer.hidesClouds()) ci.cancel();
    }

    /** On round planets the sky is drawn for where you are (LocalSkyRenderer). */
    @Inject(method = "renderSky", at = @At("HEAD"), cancellable = true)
    private void spacemod$localSky(Matrix4f frustum, Matrix4f projection, float partialTick, Camera camera, boolean foggy,
                                   Runnable fogSetup, CallbackInfo ci) {
        if (com.spacemod.client.sky.LocalSkyRenderer.render((LevelRenderer) (Object) this, frustum, projection, partialTick, camera, foggy, fogSetup)) {
            ci.cancel();
        }
    }
}
