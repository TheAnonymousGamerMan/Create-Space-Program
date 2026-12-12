package com.spacemod.mixin.sable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacemod.compat.SableAdapter;
import com.spacemod.compat.ShipTrackingSync;
import dev.ryanhcode.sable.SableConfig;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.network.udp.SableUDPServer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelTrackingSystem;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashSet;
import java.util.Set;

/** Ships load for a player by their distance on that player's screen (across seams and edges). */
@Mixin(value = SubLevelTrackingSystem.class, remap = false)
public abstract class SubLevelTrackingSystemMixin {
    @org.spongepowered.asm.mixin.Shadow @org.spongepowered.asm.mixin.Final private net.minecraft.server.level.ServerLevel level;

    @Unique private final Set<ServerPlayer> spacemod$newTracking = new HashSet<>();

    // Sable resolves departing trackers by global UUID. After a dimension
    // change that connection already owns a different plot table. Let the old
    // level forget the tracker without removing a plot in the new level.
    @com.llamalad7.mixinextras.injector.ModifyExpressionValue(
            method = {"tick", "lambda$serverWidePlayerSink$0"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;getPlayer(Ljava/util/UUID;)Lnet/minecraft/server/level/ServerPlayer;"))
    private ServerPlayer spacemod$localTracker(ServerPlayer player) {
        return player != null && player.serverLevel() == level ? player : null;
    }

    @Inject(method = "sendFullSync", at = @At("RETURN"))
    private void spacemod$trackSync(ServerPlayer player, ServerSubLevel ship, CustomPacketPayload split, CallbackInfo ci) {
        spacemod$newTracking.add(player);
    }

    @Inject(method = "sendMovementUpdates", at = @At("HEAD"))
    private void spacemod$finishSync(SubLevelContainer container, CallbackInfo ci) {
        for (ServerPlayer player : spacemod$newTracking) ShipTrackingSync.sent(player);
        spacemod$newTracking.clear();
    }

    @WrapOperation(method = "sendMovementUpdates", at = @At(value = "INVOKE",
            target = "Ldev/ryanhcode/sable/network/udp/SableUDPServer;isConnectedTo(Lnet/minecraft/server/level/ServerPlayer;)Z"))
    private boolean spacemod$orderedStart(SableUDPServer udp, ServerPlayer player, Operation<Boolean> original) {
        return !ShipTrackingSync.waiting(player) && original.call(udp, player);
    }

    /** Before Sable's tracking pass: players whose view now draws a ship somewhere else get a resync. */
    @Inject(method = "tick", at = @At("HEAD"))
    private void spacemod$frameJumps(SubLevelContainer container, CallbackInfo ci) {
        SableAdapter.checkFrameJumps(this.level, container);
    }

    @Inject(method = "shouldLoad", at = @At("HEAD"), cancellable = true)
    private void spacemod$screenDistance(Player player, Vector3dc pos, CallbackInfoReturnable<Boolean> cir) {
        Boolean r = SableAdapter.shouldLoad(player, pos, SableConfig.SUB_LEVEL_TRACKING_RANGE.getAsDouble());
        if (r != null) cir.setReturnValue(r);
    }
}
