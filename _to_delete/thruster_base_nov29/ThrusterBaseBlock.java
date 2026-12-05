package com.spacemod.content;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * The bottom half of the newer thruster (user's Blockbench model, Nov 29). Decorative for now: it
 * will become part of the thruster later. Its outline and collision follow the model's parts.
 */
public class ThrusterBaseBlock extends Block {
    private static final VoxelShape SHAPE = Shapes.or(
            Block.box(12, 0, 12, 14, 7, 14),
            Block.box(3, 0, 0, 13, 5, 2),
            Block.box(3, 0, 14, 13, 5, 16),
            Block.box(14, 0, 3, 16, 5, 13),
            Block.box(0, 0, 3, 2, 5, 13),
            Block.box(12, 0, 2, 14, 7, 4),
            Block.box(2, 0, 2, 4, 7, 4),
            Block.box(2, 0, 12, 4, 7, 14),
            Block.box(4, 3, 12, 12, 11, 14),
            Block.box(4, 3, 2, 12, 11, 4),
            Block.box(2, 3, 4, 4, 11, 12),
            Block.box(12, 3, 4, 14, 11, 12),
            Block.box(10, 8, 10, 12, 14, 12),
            Block.box(4, 8, 10, 6, 14, 12),
            Block.box(4, 8, 4, 6, 14, 6),
            Block.box(10, 8, 4, 12, 14, 6),
            Block.box(4, 11, 6, 6, 16, 10),
            Block.box(10, 11, 6, 12, 16, 10),
            Block.box(6, 11, 4, 10, 16, 6),
            Block.box(6, 11, 10, 10, 16, 12));

    public ThrusterBaseBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }
}
