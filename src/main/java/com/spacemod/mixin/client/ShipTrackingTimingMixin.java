package com.spacemod.mixin.client;

import com.spacemod.client.MousePacing;
import dev.ryanhcode.sable.network.packets.tcp.ClientboundStartTrackingSubLevelPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Measure client setup separately from drawing an already tracked ship. */
@Mixin(value = ClientboundStartTrackingSubLevelPacket.class, remap = false)
public abstract class ShipTrackingTimingMixin {
    @Inject(method = "handle", at = @At(value = "INVOKE", target = "Ldev/ryanhcode/sable/api/sublevel/ClientSubLevelContainer;allocateSubLevel(Ljava/util/UUID;IILdev/ryanhcode/sable/companion/math/Pose3d;)Ldev/ryanhcode/sable/sublevel/SubLevel;"))
    private void spacemod$beginAllocate(CallbackInfo ci) {
        MousePacing.Phase.SHIP_ALLOCATE.begin();
    }

    @Inject(method = "handle", at = @At(value = "INVOKE", target = "Ldev/ryanhcode/sable/api/sublevel/ClientSubLevelContainer;allocateSubLevel(Ljava/util/UUID;IILdev/ryanhcode/sable/companion/math/Pose3d;)Ldev/ryanhcode/sable/sublevel/SubLevel;", shift = At.Shift.AFTER))
    private void spacemod$endAllocate(CallbackInfo ci) {
        MousePacing.Phase.SHIP_ALLOCATE.end();
    }

    @Inject(method = "handle", at = @At("HEAD"))
    private void spacemod$beginTracking(CallbackInfo ci) {
        MousePacing.Phase.SHIP_START.begin();
    }

    @Inject(method = "handle", at = @At("RETURN"))
    private void spacemod$endTracking(CallbackInfo ci) {
        MousePacing.Phase.SHIP_START.end();
    }

    @Inject(method = "handle", at = @At(value = "INVOKE", target = "Ldev/ryanhcode/sable/sublevel/ClientSubLevel;updateRenderData()V"))
    private void spacemod$beginData(CallbackInfo ci) {
        MousePacing.Phase.SHIP_RENDER_DATA.begin();
    }

    @Inject(method = "handle", at = @At(value = "INVOKE", target = "Ldev/ryanhcode/sable/sublevel/ClientSubLevel;updateRenderData()V", shift = At.Shift.AFTER))
    private void spacemod$endData(CallbackInfo ci) {
        MousePacing.Phase.SHIP_RENDER_DATA.end();
    }
}
