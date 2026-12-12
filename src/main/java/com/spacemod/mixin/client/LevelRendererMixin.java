package com.spacemod.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacemod.client.corner.ColumnLighting;
import com.spacemod.client.MousePacing;
import com.spacemod.client.corner.TerrainSections;
import com.spacemod.client.corner.TerrainLayers;
import net.minecraft.client.renderer.RenderType;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import com.spacemod.client.corner.CornerRender;
import com.spacemod.client.corner.FanUniforms;
import com.spacemod.seam.ChunkBudget;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.lighting.LevelLightEngine;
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
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Works out the corner fan for this frame; only draws inside renderLevel are bent. */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Unique
    private final TerrainLayers<RenderSection> spacemod$terrain = new TerrainLayers<>();
    @Unique
    private final TerrainSections<RenderSection> spacemod$dirty = new TerrainSections<>();
    @Unique
    private final ColumnLighting spacemod$lighting = new ColumnLighting();

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void spacemod$fanBegin(DeltaTracker deltaTracker, boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer,
                                   LightTexture lightTexture, Matrix4f frustumMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
        spacemod$terrain.clear();
        CornerRender.beginFrame(camera, frustumMatrix, projectionMatrix);
    }

    @Inject(method = "setupRender", at = @At("HEAD"))
    private void spacemod$beginVisibility(CallbackInfo ci) {
        MousePacing.Phase.VISIBILITY.begin();
    }

    @Inject(method = "setupRender", at = @At("RETURN"))
    private void spacemod$endVisibility(CallbackInfo ci) {
        MousePacing.Phase.VISIBILITY.end();
    }

    @Inject(method = "compileSections", at = @At("HEAD"))
    private void spacemod$beginCompile(CallbackInfo ci) {
        spacemod$lighting.reset();
        MousePacing.Phase.COMPILE.begin();
    }

    @WrapOperation(method = "compileSections", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;lightOnInSection(Lnet/minecraft/core/SectionPos;)Z"))
    private boolean spacemod$columnReady(LevelLightEngine engine, SectionPos pos, Operation<Boolean> original) {
        // A custom engine may distinguish Y levels. Leave its checks unchanged.
        if (!CornerRender.active || !CornerRender.inLevel || engine.getClass() != LevelLightEngine.class)
            return original.call(engine, pos);
        byte status = spacemod$lighting.lookup(engine, pos.x(), pos.z());
        if (status != ColumnLighting.UNKNOWN) return status == ColumnLighting.READY;
        boolean ready = original.call(engine, pos);
        spacemod$lighting.store(pos.x(), pos.z(), ready);
        return ready;
    }

    // Vanilla constructs SectionPos before checking isDirty. Limit that work to
    // rebuild candidates, retaining the vanilla light check and edit priority.
    @ModifyExpressionValue(method = "compileSections", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;visibleSections:Lit/unimi/dsi/fastutil/objects/ObjectArrayList;"))
    private ObjectArrayList<RenderSection> spacemod$dirtySections(ObjectArrayList<RenderSection> visible) {
        if (!CornerRender.active || !CornerRender.inLevel) return visible;
        spacemod$dirty.collect(visible, RenderSection::isDirty);
        MousePacing.compileCandidates(visible.size(), spacemod$dirty.drawList().size());
        return spacemod$dirty.drawList();
    }

    @Inject(method = "compileSections", at = @At("RETURN"))
    private void spacemod$endCompile(CallbackInfo ci) {
        MousePacing.lightChecks(spacemod$lighting.checks(), spacemod$lighting.hits());
        spacemod$lighting.reset();
        spacemod$dirty.clear();
        MousePacing.Phase.COMPILE.end();
    }

    @Inject(method = "renderSectionLayer", at = @At("HEAD"))
    private void spacemod$beginTerrain(CallbackInfo ci) {
        MousePacing.Phase.TERRAIN.begin();
    }

    @Inject(method = "renderSectionLayer", at = @At("RETURN"))
    private void spacemod$endTerrain(CallbackInfo ci) {
        MousePacing.Phase.TERRAIN.end();
    }

    // Corner rendering can reach empty sections. Filter once after uploads,
    // only for layer draws. Block entities still use the original list.
    @ModifyExpressionValue(method = "renderSectionLayer", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;visibleSections:Lit/unimi/dsi/fastutil/objects/ObjectArrayList;"))
    private ObjectArrayList<RenderSection> spacemod$terrainSections(ObjectArrayList<RenderSection> visible, RenderType layer) {
        if (!CornerRender.active || !CornerRender.inLevel) return visible;
        if (!spacemod$terrain.matches(visible)) {
            spacemod$terrain.collect(visible, RenderSection::getCompiled);
            MousePacing.terrainSections(visible.size(), spacemod$terrain.drawable(), spacemod$terrain.forwardEntries());
        }
        return spacemod$terrain.forLayer(layer);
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
        spacemod$terrain.clear();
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
