package com.spacemod.content;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import javax.annotation.Nullable;

/**
 * The top of the Thruster (user's Blockbench model "rocket2", Dec 2). On a Thruster Base right
 * below it the two make one engine, nozzle down, pushing the ship up by the Flight Computer's
 * throttle (ThrusterTopBlockEntity); on its own it does nothing. Outline and collision follow
 * the model's parts.
 */
public class ThrusterTopBlock extends BaseEntityBlock {
    public static final MapCodec<ThrusterTopBlock> CODEC = simpleCodec(ThrusterTopBlock::new);

    private static final VoxelShape SHAPE = Shapes.or(
            Block.box(3, 4, 3, 13, 8, 13),
            Block.box(4, 0, 4, 12, 4, 12),
            Block.box(1, 8, 1, 15, 12, 15),
            Block.box(0, 12, 0, 16, 16, 16),
            Block.box(2, 2, 5, 3, 8, 6),
            Block.box(2, 1, 5, 4, 2, 6),
            Block.box(5, 4, 0, 6, 12, 1),
            Block.box(5, 4, 1, 6, 5, 3),
            Block.box(11, 4, 1, 12, 5, 3),
            Block.box(11, 4, 0, 12, 12, 1),
            Block.box(15, 4, 9, 16, 12, 10),
            Block.box(14, 5, 5, 15, 8, 6),
            Block.box(13, 4, 9, 15, 5, 10),
            Block.box(13, 5, 5, 14, 6, 6),
            Block.box(8, 6, 15, 9, 12, 16),
            Block.box(10, 2, 13, 11, 8, 14),
            Block.box(10, 1, 12, 11, 2, 14),
            Block.box(0, 6, 10, 1, 12, 11),
            Block.box(0, 5, 10, 3, 6, 11),
            Block.box(4, 4, 15, 5, 10, 16),
            Block.box(4, 10, 14.8, 5, 11, 15.8),
            Block.box(8, 6, 13, 9, 7, 15),
            Block.box(4, 4, 13, 5, 5, 15));

    public ThrusterTopBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ThrusterTopBlockEntity(pos, state);
    }
}
