package com.spacemod.mixin.client;

import com.spacemod.client.MousePacing;
import dev.ryanhcode.sable.sublevel.render.dispatcher.FancySubLevelRenderDispatcher;
import dev.ryanhcode.sable.sublevel.render.dispatcher.VanillaSubLevelRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Sable dispatch can overlap vanilla terrain phases. Keep it separate from their totals. */
@Mixin(value = {VanillaSubLevelRenderDispatcher.class, FancySubLevelRenderDispatcher.class}, remap = false)
public abstract class ShipRenderTimingMixin {
    @Inject(method = {"updateCulling", "renderSectionLayer", "renderAfterSections", "renderBlockEntities"}, at = @At("HEAD"))
    private void spacemod$beginShipRender(CallbackInfo ci) {
        MousePacing.Phase.SHIP_RENDER.begin();
    }

    @Inject(method = {"updateCulling", "renderSectionLayer", "renderAfterSections", "renderBlockEntities"}, at = @At("RETURN"))
    private void spacemod$endShipRender(CallbackInfo ci) {
        MousePacing.Phase.SHIP_RENDER.end();
    }
}
