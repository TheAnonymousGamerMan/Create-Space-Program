package com.spacemod.mixin.sable;

import com.spacemod.compat.SableAdapter;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.UUID;

/** Simulated's physics staff: the clicked point (lock) arrives in the player's view; put it in the ship's frame. */
@Mixin(targets = "dev.simulated_team.simulated.network.packets.physics_staff.PhysicsStaffActionPacket", remap = false)
public abstract class PhysicsStaffActionPacketMixin {
    @Shadow @Final protected UUID subLevel;
    @Shadow @Final @Mutable protected Vector3d location;

    @ModifyVariable(method = "handle", at = @At("STORE"), ordinal = 0, require = 0)
    private Player spacemod$toShipFrame(Player player) {
        if (player instanceof ServerPlayer sp) {
            Vector3d p = SableAdapter.staffPoint(sp, this.subLevel, this.location);
            if (p != null) this.location = p;
        }
        return player;
    }
}
