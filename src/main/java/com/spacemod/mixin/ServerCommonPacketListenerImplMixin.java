package com.spacemod.mixin;

import com.spacemod.seam.PacketFolding;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;

/** Every packet to a player on a round planet goes through here: rewrite it into their view. */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ServerCommonPacketListenerImplMixin {

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V",
            at = @At("HEAD"), cancellable = true)
    private void spacemod$toClientView(Packet<?> packet, @Nullable PacketSendListener listener, CallbackInfo ci) {
        if (!((Object) this instanceof ServerGamePacketListenerImpl game) || game.player == null) return;
        // Never tell a client to forget a chunk inside Sable's ship storage: Sable's client throws
        // "Cannot drop chunks in plot" and the player is kicked with "Network Protocol Error"
        // (Nov 27: joining a world while seated in a ship in space; the first chunk view was centred
        // on the seat's storage position before the plot guard moved it). Sable keeps those chunks
        // in step itself.
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket f) {
            var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(game.player.serverLevel());
            if (container != null && container.inBounds(f.pos())) {
                ci.cancel();
                return;
            }
        }
        if (PacketFolding.bypassing()) return;
        Packet<?> out = PacketFolding.toClient(game.player, packet);
        if (out == packet) return;
        ci.cancel();
        if (out != null) PacketFolding.sendBypass((ServerCommonPacketListenerImpl) (Object) this, out, listener);
    }

    /** Mod packets from the client: positions in the player's view become real ones (see ModPackets). */
    @org.spongepowered.asm.mixin.injection.ModifyVariable(method = "handleCustomPayload", at = @At("HEAD"), argsOnly = true)
    private net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket spacemod$fromClientView(
            net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket packet) {
        if (!((Object) this instanceof ServerGamePacketListenerImpl game) || game.player == null) return packet;
        var payload = com.spacemod.seam.ModPackets.toServer(game.player, packet.payload());
        return payload == packet.payload() ? packet : new net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket(payload);
    }
}
