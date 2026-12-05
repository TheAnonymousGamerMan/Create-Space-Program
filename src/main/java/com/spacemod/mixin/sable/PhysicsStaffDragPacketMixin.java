package com.spacemod.mixin.sable;

import com.spacemod.compat.SableAdapter;
import net.minecraft.server.level.ServerPlayer;
import org.joml.Quaterniondc;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.UUID;

/**
 * Simulated's physics staff (in the Aeronautics jar, targeted by name): the drag goal and the
 * ship's wanted orientation arrive in the player's view; turn them into the ship's frame. Fields
 * are replaced, not changed in place (in singleplayer the client shares these objects).
 */
@Mixin(targets = "dev.simulated_team.simulated.network.packets.physics_staff.PhysicsStaffDragPacket", remap = false)
public abstract class PhysicsStaffDragPacketMixin {
    @Shadow @Final private UUID subLevel;
    @Shadow @Final @Mutable private Vector3dc playerRelativeGoal;
    @Shadow @Final @Mutable private Quaterniondc orientation;

    @ModifyVariable(method = "handle", at = @At("STORE"), ordinal = 0, require = 0)
    private ServerPlayer spacemod$toShipFrame(ServerPlayer player) {
        Object[] r = SableAdapter.staffDrag(player, this.subLevel, this.playerRelativeGoal, this.orientation);
        if (r != null) {
            this.playerRelativeGoal = (Vector3dc) r[0];
            this.orientation = (Quaterniondc) r[1];
        }
        return player;
    }
}
