package com.spacemod.mixin.sable;

import com.spacemod.compat.SableAdapter;
import dev.ryanhcode.sable.network.udp.SableUDPPacket;
import dev.ryanhcode.sable.network.udp.SableUDPServer;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Ship movement sent over Sable's own UDP channel is redrawn per player too. */
@Mixin(value = SableUDPServer.class, remap = false)
public abstract class SableUDPServerMixin {
    @Inject(method = "sendUDPPacket", at = @At("HEAD"), cancellable = true)
    private void spacemod$fold(ServerPlayer player, SableUDPPacket packet, boolean flush, CallbackInfoReturnable<Boolean> cir) {
        if (SableAdapter.REENTRY.get()) return;
        SableUDPPacket r = SableAdapter.rewriteUdp(player, packet);
        if (r == packet) return;
        SableAdapter.REENTRY.set(true);
        try {
            cir.setReturnValue(((SableUDPServer) (Object) this).sendUDPPacket(player, r, flush));
        } finally {
            SableAdapter.REENTRY.set(false);
        }
    }
}
