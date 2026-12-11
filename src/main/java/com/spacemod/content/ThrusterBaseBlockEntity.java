package com.spacemod.content;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The Thruster Base's gimbal (Dec 10): the nozzle's tilt off straight down, as a vector (ship axes,
 * radians: direction of the push's lean times its angle), set by the Thruster Top above while it
 * fires and sent to clients, which draw the bell swung about its top (ThrusterBaseRenderer).
 */
public class ThrusterBaseBlockEntity extends BlockEntity {
    /** The tilt now (server: last set; client: last received). */
    public float tx, ty, tz;
    /** Client: the tilt drawn, easing towards the one received. */
    public float sx, sy, sz;
    private long sentTick = -1000; // not Long.MIN_VALUE: now - MIN_VALUE overflows negative, so nothing was ever sent (Dec 10)
    private float sentX, sentY, sentZ;
    private static long logTick = -1000;

    public ThrusterBaseBlockEntity(BlockPos pos, BlockState state) {
        super(SpaceBlocks.THRUSTER_BASE_BE.get(), pos, state);
    }

    /** Server: the new tilt; sent on when it moved more than about a third of a degree (at most every 2 ticks), or came to rest. */
    public void setTilt(double x, double y, double z) {
        tx = (float) x;
        ty = (float) y;
        tz = (float) z;
        if (level == null || level.isClientSide) return;
        long now = level.getGameTime();
        double moved = Math.sqrt((tx - sentX) * (tx - sentX) + (ty - sentY) * (ty - sentY) + (tz - sentZ) * (tz - sentZ));
        boolean rest = tx == 0 && ty == 0 && tz == 0 && (sentX != 0 || sentY != 0 || sentZ != 0);
        if ((moved > 0.006 && now - sentTick >= 2) || rest) {
            sentTick = now;
            sentX = tx;
            sentY = ty;
            sentZ = tz;
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 2);
            if (now - logTick >= 20) { // diagnostics (Dec 10: in game the bell didn't swing)
                logTick = now;
                com.spacemod.SpaceMod.LOGGER.debug("[gimbal] server: base at {} tilt {} deg sent", worldPosition.toShortString(),
                        String.format("%.2f", Math.toDegrees(Math.sqrt(tx * tx + ty * ty + tz * tz))));
            }
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putFloat("TiltX", tx);
        tag.putFloat("TiltY", ty);
        tag.putFloat("TiltZ", tz);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        tx = tag.getFloat("TiltX");
        ty = tag.getFloat("TiltY");
        tz = tag.getFloat("TiltZ");
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return saveWithoutMetadata(registries);
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
