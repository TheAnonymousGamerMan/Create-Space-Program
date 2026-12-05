package com.spacemod.mixin.sable;

import com.spacemod.compat.SableAdapter;
import dev.ryanhcode.sable.SableConfig;
import dev.ryanhcode.sable.sublevel.system.SubLevelTrackingSystem;
import net.minecraft.world.entity.player.Player;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Ships load for a player by their distance on that player's screen (across seams and edges). */
@Mixin(value = SubLevelTrackingSystem.class, remap = false)
public abstract class SubLevelTrackingSystemMixin {
    @org.spongepowered.asm.mixin.Shadow @org.spongepowered.asm.mixin.Final private net.minecraft.server.level.ServerLevel level;

    /** Before Sable's tracking pass: players whose view now draws a ship somewhere else get a resync. */
    @Inject(method = "tick", at = @At("HEAD"))
    private void spacemod$frameJumps(dev.ryanhcode.sable.api.sublevel.SubLevelContainer container, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        SableAdapter.checkFrameJumps(this.level, container);
    }

    @Inject(method = "shouldLoad", at = @At("HEAD"), cancellable = true)
    private void spacemod$screenDistance(Player player, Vector3dc pos, CallbackInfoReturnable<Boolean> cir) {
        Boolean r = SableAdapter.shouldLoad(player, pos, SableConfig.SUB_LEVEL_TRACKING_RANGE.getAsDouble());
        if (r != null) cir.setReturnValue(r);
    }
}
