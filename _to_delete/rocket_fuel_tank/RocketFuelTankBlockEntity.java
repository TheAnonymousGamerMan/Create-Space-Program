package com.spacemod.content;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.fluids.capability.templates.FluidTank;

/**
 * The Rocket Fuel Tank's contents (Dec 11): a FluidTank that takes only Rocket Fuel. Whenever the
 * amount changes, the block's FILL is set to match (rounded up, so any fuel shows), which changes
 * its Sable mass.
 */
public class RocketFuelTankBlockEntity extends BlockEntity {
    /** The tank (its own class, so Fuel can tell fuel that weighs from Create's weightless tanks). */
    public final class Tank extends FluidTank {
        Tank() {
            super(RocketFuelTankBlock.CAPACITY, s -> s.is(SpaceFluids.ROCKET_FUEL.get()));
        }

        @Override
        protected void onContentsChanged() {
            changed();
        }
    }

    public final Tank tank = new Tank();

    public RocketFuelTankBlockEntity(BlockPos pos, BlockState state) {
        super(SpaceBlocks.ROCKET_FUEL_TANK_BE.get(), pos, state);
    }

    private void changed() {
        setChanged();
        if (level == null || level.isClientSide) return;
        int fill = (int) Math.ceil(tank.getFluidAmount() * 8.0 / RocketFuelTankBlock.CAPACITY);
        BlockState s = getBlockState();
        if (s.hasProperty(RocketFuelTankBlock.FILL) && s.getValue(RocketFuelTankBlock.FILL) != fill)
            level.setBlock(worldPosition, s.setValue(RocketFuelTankBlock.FILL, Math.max(0, Math.min(8, fill))), 3);
        else
            level.sendBlockUpdated(worldPosition, s, s, 2);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.put("Tank", tank.writeToNBT(registries, new CompoundTag()));
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        tank.readFromNBT(registries, tag.getCompound("Tank"));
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
