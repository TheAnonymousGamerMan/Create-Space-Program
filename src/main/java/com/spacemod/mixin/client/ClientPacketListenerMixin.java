package com.spacemod.mixin.client;

import com.spacemod.client.ChunkWatchClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.world.entity.RelativeMovement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    // After vanilla's thread check, while the old position is still available.
    @Inject(method = "handleMovePlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Player;setPos(DDD)V"))
    private void spacemod$beforePosition(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        var relative = packet.getRelativeArguments();
        double dx = packet.getX() - (relative.contains(RelativeMovement.X) ? 0 : player.getX());
        double dy = packet.getY() - (relative.contains(RelativeMovement.Y) ? 0 : player.getY());
        double dz = packet.getZ() - (relative.contains(RelativeMovement.Z) ? 0 : player.getZ());
        if (dx * dx + dy * dy + dz * dz > 16 * 16) ChunkWatchClient.resetMotion();
    }
}
