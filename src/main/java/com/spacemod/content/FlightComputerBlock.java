package com.spacemod.content;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;

import javax.annotation.Nullable;

/**
 * Makes a Sable ship a spacecraft: orbital gravity, throttle for its Rocket Engines, and
 * reaction-wheel attitude control from a pilot sitting in a seat on the same ship.
 *
 * FACING is the craft's nose ("forward"). Placed normally it is the direction you look (level);
 * placed while sneaking it is UP (a rocket), and TOP is then the direction you were facing.
 * For a level nose, the top is up.
 */
public class FlightComputerBlock extends BaseEntityBlock {
    public static final DirectionProperty FACING = BlockStateProperties.FACING;
    /** Its own name: vanilla's HORIZONTAL_FACING is also called "facing", which clashes with FACING. */
    public static final DirectionProperty TOP = DirectionProperty.create("top", Direction.Plane.HORIZONTAL);
    public static final MapCodec<FlightComputerBlock> CODEC = simpleCodec(FlightComputerBlock::new);

    public FlightComputerBlock(Properties props) {
        super(props);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH).setValue(TOP, Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> b) {
        b.add(FACING, TOP);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        Direction look = ctx.getHorizontalDirection();
        if (ctx.getPlayer() != null && ctx.getPlayer().isShiftKeyDown()) {
            return defaultBlockState().setValue(FACING, Direction.UP).setValue(TOP, look);
        }
        return defaultBlockState().setValue(FACING, look).setValue(TOP, look);
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new FlightComputerBlockEntity(pos, state);
    }
}
