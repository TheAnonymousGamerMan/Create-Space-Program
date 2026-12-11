package com.spacemod.content;

import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A Reaction Wheel on a ship (Dec 11): nothing to do each tick itself; Flight counts these among
 * the ship's actors (Craft.wheels) and the Flight Computer turns the ship with their torque.
 */
public class ReactionWheelBlockEntity extends BlockEntity implements BlockEntitySubLevelActor {
    public ReactionWheelBlockEntity(BlockPos pos, BlockState state) {
        super(SpaceBlocks.REACTION_WHEEL_BE.get(), pos, state);
    }
}
