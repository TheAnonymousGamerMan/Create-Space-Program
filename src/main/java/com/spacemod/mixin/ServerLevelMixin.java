package com.spacemod.mixin;

import com.spacemod.seam.Cell;
import com.spacemod.seam.PlayerView;
import com.spacemod.seam.Seam;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import com.spacemod.planet.Atlas;
import com.spacemod.seam.Alias;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;

/**
 * Particles: range measured in the player's view.
 * Unused areas of the plane (beside turned cube edges) hold generated filler terrain that nobody
 * sees and that is not real land: nothing in them ticks, so it can never act on real blocks
 * through the edge redirection (e.g. filler leaves decaying, filler grass spreading).
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {

    @Inject(method = "sendParticles(Lnet/minecraft/server/level/ServerPlayer;ZDDDLnet/minecraft/network/protocol/Packet;)Z",
            at = @At("HEAD"), cancellable = true)
    private void spacemod$particlesInView(ServerPlayer player, boolean longDistance, double x, double y, double z,
                                          Packet<?> packet, CallbackInfoReturnable<Boolean> cir) {
        if (player.level() != (Object) this || !Seam.foldableZ(z)) return;
        PlayerView v = Seam.existingView(player);
        if (v == null) return;
        Cell c = v.primaryCell(x, z);
        boolean near = false;
        if (c != null) {
            double dx = c.clientX(v.atlas, x, z) - v.clientX, dz = c.clientZ(v.atlas, x, z) - v.clientZ, dy = y - player.getY();
            double range = longDistance ? 512.0 : 32.0;
            near = dx * dx + dy * dy + dz * dz < range * range;
        }
        if (near) player.connection.send(packet);
        cir.setReturnValue(near);
    }

    @Inject(method = "tickChunk", at = @At("HEAD"), cancellable = true)
    private void spacemod$noRandomTicksInUnused(LevelChunk chunk, int randomTickSpeed, CallbackInfo ci) {
        Atlas a = Alias.atlas((ServerLevel) (Object) this);
        if (a != null && Alias.unusedChunk(a, chunk.getPos().x, chunk.getPos().z)) ci.cancel();
    }

    @Inject(method = "shouldTickBlocksAt(J)Z", at = @At("HEAD"), cancellable = true)
    private void spacemod$noBlockEntitiesInUnused(long chunkPos, CallbackInfoReturnable<Boolean> cir) {
        Atlas a = Alias.atlas((ServerLevel) (Object) this);
        if (a != null && Alias.unusedChunk(a, ChunkPos.getX(chunkPos), ChunkPos.getZ(chunkPos))) cir.setReturnValue(false);
    }

    // ---- scheduled ticks past a turned edge --------------------------------------------
    // Game logic running "next to" a turned edge (a lamp switching off, water reacting to a
    // neighbour) schedules its tick at the unused position, whose chunk never ticks. Move the
    // tick onto the real block over the edge, where it runs with the real block's state.
    // These override LevelAccessor's default methods.

    @org.spongepowered.asm.mixin.Unique
    private BlockPos spacemod$tickPos(BlockPos pos) {
        ServerLevel self = (ServerLevel) (Object) this;
        Atlas a = Alias.atlas(self);
        if (a == null) return pos;
        Alias.Hit h = Alias.resolve(a, pos.getX(), pos.getZ());
        return h == null ? pos : h.pos(pos.getY());
    }

    public void scheduleTick(BlockPos pos, Block block, int delay, TickPriority priority) {
        ServerLevel self = (ServerLevel) (Object) this;
        self.getBlockTicks().schedule(new ScheduledTick<>(block, spacemod$tickPos(pos),
                self.getLevelData().getGameTime() + (long) delay, priority, self.nextSubTickCount()));
    }

    public void scheduleTick(BlockPos pos, Block block, int delay) {
        ServerLevel self = (ServerLevel) (Object) this;
        self.getBlockTicks().schedule(new ScheduledTick<>(block, spacemod$tickPos(pos),
                self.getLevelData().getGameTime() + (long) delay, self.nextSubTickCount()));
    }

    public void scheduleTick(BlockPos pos, Fluid fluid, int delay, TickPriority priority) {
        ServerLevel self = (ServerLevel) (Object) this;
        self.getFluidTicks().schedule(new ScheduledTick<>(fluid, spacemod$tickPos(pos),
                self.getLevelData().getGameTime() + (long) delay, priority, self.nextSubTickCount()));
    }

    public void scheduleTick(BlockPos pos, Fluid fluid, int delay) {
        ServerLevel self = (ServerLevel) (Object) this;
        self.getFluidTicks().schedule(new ScheduledTick<>(fluid, spacemod$tickPos(pos),
                self.getLevelData().getGameTime() + (long) delay, self.nextSubTickCount()));
    }
}
