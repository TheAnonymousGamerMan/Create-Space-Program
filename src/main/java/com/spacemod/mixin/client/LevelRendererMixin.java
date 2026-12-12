package com.spacemod.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.spacemod.client.corner.CornerRender;
import com.spacemod.client.corner.FanUniforms;
import com.spacemod.seam.ChunkBudget;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.BlockPos;
import java.util.Iterator;
import java.util.List;
import org.spongepowered.asm.mixin.injection.Redirect;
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

    @ModifyExpressionValue(method = "renderSectionLayer", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;getShader()Lnet/minecraft/client/renderer/ShaderInstance;"))
    private ShaderInstance spacemod$alignedTerrain(ShaderInstance shader) {
        return FanUniforms.terrainShader(shader);
    }

    // Select before vanilla creates render regions and clears dirty flags.
    // Leave immediate player edits, uploads and transparency sorting alone.
    @Redirect(method = "compileSections", at = @At(value = "INVOKE",
            target = "Ljava/util/List;iterator()Ljava/util/Iterator;"))
    private Iterator<RenderSection> spacemod$meshQueue(List<RenderSection> dirty, Camera camera) {
        if (dirty.isEmpty() || !(CornerRender.active || com.spacemod.client.globe.Curvature.on()))
            return dirty.iterator();
        var dispatcher = ((LevelRenderer) (Object) this).getSectionRenderDispatcher();
        int count = ChunkBudget.meshes(dispatcher.getToBatchCount());
        if (count == 0) return java.util.Collections.emptyIterator();
        if (dirty.size() <= count) return dirty.iterator();
        BlockPos eye = camera.getBlockPosition().offset(-8, -8, -8);
        return com.google.common.collect.Ordering.from(java.util.Comparator
                .comparingDouble((RenderSection section) -> eye.distSqr(section.getOrigin())))
                .leastOf(dirty, count).iterator();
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
