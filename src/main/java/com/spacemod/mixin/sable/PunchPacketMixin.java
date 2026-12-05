package com.spacemod.mixin.sable;

import com.spacemod.compat.SableAdapter;
import dev.ryanhcode.sable.network.packets.tcp.ServerboundPunchSubLevelPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Punching a ship: the hit offset and direction come in the player's view orientation; turn them into the ship's. */
@Mixin(value = ServerboundPunchSubLevelPacket.class, remap = false)
public abstract class PunchPacketMixin {
    @Shadow @Final private BlockPos punchedBlock;

    @ModifyVariable(method = "handle", at = @At("STORE"), ordinal = 0)
    private Player spacemod$puncher(Player player) {
        SableAdapter.PUNCHER.set(player);
        return player;
    }

    @Redirect(method = "handle", at = @At(value = "NEW", target = "(Lorg/joml/Vector3dc;)Lorg/joml/Vector3d;", ordinal = 0))
    private Vector3d spacemod$hitOffset(Vector3dc v) {
        return SableAdapter.punchVector(this.punchedBlock, v, false);
    }

    @Redirect(method = "handle", at = @At(value = "NEW", target = "(Lorg/joml/Vector3dc;)Lorg/joml/Vector3d;", ordinal = 1))
    private Vector3d spacemod$direction(Vector3dc v) {
        return SableAdapter.punchVector(this.punchedBlock, v, true);
    }
}
