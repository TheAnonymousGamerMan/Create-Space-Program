package com.spacemod.content;

import com.simibubi.create.content.kinetics.base.KineticBlock;
import com.simibubi.create.foundation.block.IBE;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Low Pressurizer and High Pressurizer: Create machines driven by a shaft from below. While they
 * turn they make a low (or a high) in the planet's weather where they stand, deeper the faster they
 * turn (16 RPM weak, 256 RPM strong), costing stress per RPM (pressurizerStress). Pressurizers near
 * each other make one system: lows add up, a low and a high weaken each other, and the total is
 * capped. The system stays on them (on a ship it follows the ship), deepens over about a weather
 * hour and fills over a few hours once they stop. See weather/Pressurizers.
 */
public class PressurizerBlock extends KineticBlock implements IBE<PressurizerBlockEntity> {
    /** -1 low, +1 high. */
    public final int sign;

    public PressurizerBlock(Properties props, int sign) {
        super(props);
        this.sign = sign;
    }

    @Override
    public Direction.Axis getRotationAxis(BlockState state) {
        return Direction.Axis.Y;
    }

    @Override
    public boolean hasShaftTowards(LevelReader world, BlockPos pos, BlockState state, Direction face) {
        return face == Direction.DOWN;
    }

    @Override
    public Class<PressurizerBlockEntity> getBlockEntityClass() {
        return PressurizerBlockEntity.class;
    }

    @Override
    public BlockEntityType<? extends PressurizerBlockEntity> getBlockEntityType() {
        return SpaceBlocks.PRESSURIZER_BE.get();
    }
}
