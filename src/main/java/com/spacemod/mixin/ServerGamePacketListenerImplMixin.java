package com.spacemod.mixin;

import com.spacemod.planet.RigidMap;
import com.spacemod.seam.PacketFolding;
import com.spacemod.seam.SeamListener;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Maps positions the client sends back to the real world.
 *
 * Handlers are first called on the network thread, which re-queues them on the server thread;
 * we only fold on the server thread so each packet is folded exactly once.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin implements SeamListener {

    @Shadow
    public ServerPlayer player;

    @Shadow private double firstGoodX;
    @Shadow private double firstGoodZ;
    @Shadow private double lastGoodX;
    @Shadow private double lastGoodZ;
    @Shadow private double vehicleFirstGoodX;
    @Shadow private double vehicleFirstGoodZ;
    @Shadow private double vehicleLastGoodX;
    @Shadow private double vehicleLastGoodZ;
    @Shadow private Vec3 awaitingPositionFromClient;

    private boolean spacemod$onServerThread() {
        return this.player != null && this.player.server.isSameThread();
    }

    @Override
    public void spacemod$transform(RigidMap rot, double fromX, double fromZ, double toX, double toZ) {
        double[] p;
        p = spacemod$move(rot, fromX, fromZ, toX, toZ, firstGoodX, firstGoodZ);
        firstGoodX = p[0]; firstGoodZ = p[1];
        p = spacemod$move(rot, fromX, fromZ, toX, toZ, lastGoodX, lastGoodZ);
        lastGoodX = p[0]; lastGoodZ = p[1];
        p = spacemod$move(rot, fromX, fromZ, toX, toZ, vehicleFirstGoodX, vehicleFirstGoodZ);
        vehicleFirstGoodX = p[0]; vehicleFirstGoodZ = p[1];
        p = spacemod$move(rot, fromX, fromZ, toX, toZ, vehicleLastGoodX, vehicleLastGoodZ);
        vehicleLastGoodX = p[0]; vehicleLastGoodZ = p[1];
        if (awaitingPositionFromClient != null) {
            p = spacemod$move(rot, fromX, fromZ, toX, toZ, awaitingPositionFromClient.x, awaitingPositionFromClient.z);
            awaitingPositionFromClient = new Vec3(p[0], awaitingPositionFromClient.y, p[1]);
        }
    }

    private static double[] spacemod$move(RigidMap rot, double fromX, double fromZ, double toX, double toZ, double x, double z) {
        double dx = x - fromX, dz = z - fromZ;
        return new double[]{toX + rot.dx(dx, dz), toZ + rot.dz(dx, dz)};
    }

    @Inject(method = "handleMovePlayer", at = @At("HEAD"))
    private void spacemod$foldMovePlayer(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        if (!spacemod$onServerThread()) return;
        // standing on a Sable ship: positions are inside the ship (Sable converts them later)
        if (com.spacemod.compat.SableAdapter.foldPlotMove(this.player, packet)) return;
        PacketFolding.foldMovePlayer(this.player, packet);
    }

    @Inject(method = "handleMoveVehicle", at = @At("HEAD"))
    private void spacemod$foldMoveVehicle(ServerboundMoveVehiclePacket packet, CallbackInfo ci) {
        if (spacemod$onServerThread()) PacketFolding.foldMoveVehicle(this.player, packet);
    }

    @Inject(method = "handleUseItemOn", at = @At("HEAD"))
    private void spacemod$foldUseItemOn(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        if (spacemod$onServerThread()) PacketFolding.foldUseItemOn(this.player, packet);
    }

    @Inject(method = "handleUseItem", at = @At("HEAD"))
    private void spacemod$foldUseItem(ServerboundUseItemPacket packet, CallbackInfo ci) {
        if (spacemod$onServerThread()) PacketFolding.foldUseItem(this.player, packet);
    }

    @Inject(method = "handlePlayerAction", at = @At("HEAD"))
    private void spacemod$foldPlayerAction(ServerboundPlayerActionPacket packet, CallbackInfo ci) {
        if (spacemod$onServerThread()) PacketFolding.foldPlayerAction(this.player, packet);
    }

    @Inject(method = "handleSignUpdate", at = @At("HEAD"))
    private void spacemod$foldSignUpdate(ServerboundSignUpdatePacket packet, CallbackInfo ci) {
        if (spacemod$onServerThread()) PacketFolding.foldSignUpdate(this.player, packet);
    }

    @Inject(method = "handleInteract", at = @At("HEAD"))
    private void spacemod$foldInteract(ServerboundInteractPacket packet, CallbackInfo ci) {
        if (spacemod$onServerThread()) PacketFolding.foldInteract(this.player, packet);
    }
}
