package com.spacemod.mixin;

import com.spacemod.seam.Cell;
import com.spacemod.seam.PlayerView;
import com.spacemod.seam.Seam;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Sounds and level events also reach players who are close in their own view (across the seam,
 * an edge or a corner) but far in real coordinates. Adds to the normal broadcast (which Sable
 * replaces) instead of replacing it, so each player gets the packet at most once.
 */
@Mixin(PlayerList.class)
public abstract class PlayerListMixin {

    @Shadow
    @Final
    private List<ServerPlayer> players;

    @Inject(method = "broadcast", at = @At("HEAD"))
    private void spacemod$broadcastInView(@Nullable Player except, double x, double y, double z, double radius,
                                          ResourceKey<Level> dimension, Packet<?> packet, CallbackInfo ci) {
        if (!Seam.foldableZ(z)) return;
        double r2 = radius * radius;
        for (ServerPlayer p : this.players) {
            if (p == except || p.level().dimension() != dimension) continue;
            double dx = x - p.getX(), dy = y - p.getY(), dz = z - p.getZ();
            if (dx * dx + dy * dy + dz * dz < r2) continue; // the normal broadcast handles it
            PlayerView v = Seam.existingView(p);
            if (v == null) continue;
            Cell c = v.primaryCell(x, z);
            if (c == null) continue;
            double cx = c.clientX(v.atlas, x, z) - v.clientX, cz = c.clientZ(v.atlas, x, z) - v.clientZ;
            if (cx * cx + dy * dy + cz * cz < r2) p.connection.send(packet);
        }
    }
}
