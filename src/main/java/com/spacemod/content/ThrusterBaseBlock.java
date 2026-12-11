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

/**
 * The bottom half of the Thruster, its nozzle bell (user's Blockbench model "rocket1", Dec 2). Its
 * outline and collision follow the model's parts (the top cap, a pixel above the block, is cut at
 * its top). Dec 10: the bell gimbals: it is drawn by ThrusterBaseRenderer, swung about its top by
 * the tilt the Thruster Top above gives it (ThrusterBaseBlockEntity), not as a fixed block model.
 */
public class ThrusterBaseBlock extends BaseEntityBlock {
    /** Its tier (Dec 10): iron, diamond, brass or netherite, each a block of its own. */
    public final ThrusterTier tier;

    private static final VoxelShape SHAPE = Shapes.or(
            Block.box(2, 4, 5, 3, 6, 11),
            Block.box(1, 2, 5, 2, 4, 11),
            Block.box(1, 0, 3, 2, 2, 6),
            Block.box(1, 0, 10, 2, 2, 13),
            Block.box(0, 0, 6, 1, 2, 10),
            Block.box(15, 0, 6, 16, 2, 10),
            Block.box(14, 0, 10, 15, 2, 13),
            Block.box(14, 0, 3, 15, 2, 6),
            Block.box(10, 0, 1, 13, 2, 2),
            Block.box(3, 0, 1, 6, 2, 2),
            Block.box(3, 0, 14, 6, 2, 15),
            Block.box(6, 0, 15, 10, 2, 16),
            Block.box(6, 0, 0, 10, 2, 1),
            Block.box(10, 0, 14, 13, 2, 15),
            Block.box(14, 2, 5, 15, 4, 11),
            Block.box(3, 4, 11, 4, 6, 12),
            Block.box(4, 4, 12, 5, 6, 13),
            Block.box(4, 6, 11, 5, 8, 12),
            Block.box(5, 8, 11, 6, 10, 12),
            Block.box(5, 8, 4, 6, 10, 5),
            Block.box(10, 8, 4, 11, 10, 5),
            Block.box(10, 10, 5, 11, 11, 6),
            Block.box(5, 10, 5, 6, 11, 6),
            Block.box(5, 10, 10, 6, 11, 11),
            Block.box(10, 10, 10, 11, 11, 11),
            Block.box(6, 11, 5, 10, 14, 11),
            Block.box(7, 10, 7, 9, 11, 9),
            Block.box(7.5, 9, 7.5, 8.5, 10, 8.5),
            Block.box(10, 8, 11, 11, 10, 12),
            Block.box(11, 8, 10, 12, 10, 11),
            Block.box(11, 8, 5, 12, 10, 6),
            Block.box(4, 8, 5, 5, 10, 6),
            Block.box(4, 8, 10, 5, 10, 11),
            Block.box(11, 6, 11, 12, 8, 12),
            Block.box(4, 6, 4, 5, 8, 5),
            Block.box(3, 6, 5, 4, 8, 11),
            Block.box(12, 6, 5, 13, 8, 11),
            Block.box(5, 6, 3, 11, 8, 4),
            Block.box(6, 8, 3, 10, 10, 4),
            Block.box(6, 10, 4, 10, 11, 5),
            Block.box(6, 10, 11, 10, 11, 12),
            Block.box(11, 10, 6, 12, 11, 10),
            Block.box(10, 11, 6, 11, 14, 10),
            Block.box(5, 14, 5, 11, 15, 11),
            Block.box(5, 11, 6, 6, 14, 10),
            Block.box(10, 15, 6, 11, 16, 10),
            Block.box(6, 15, 5, 10, 16, 11),
            Block.box(5, 15, 6, 6, 16, 10),
            Block.box(4, 10, 6, 5, 11, 10),
            Block.box(6, 8, 12, 10, 10, 13),
            Block.box(12, 8, 6, 13, 10, 10),
            Block.box(3, 8, 6, 4, 10, 10),
            Block.box(5, 6, 12, 11, 8, 13),
            Block.box(11, 6, 4, 12, 8, 5),
            Block.box(11, 4, 12, 12, 6, 13),
            Block.box(12, 4, 11, 13, 6, 12),
            Block.box(13, 0, 13, 14, 2, 14),
            Block.box(13, 0, 2, 14, 2, 3),
            Block.box(2, 0, 2, 3, 2, 3),
            Block.box(2, 0, 13, 3, 2, 14),
            Block.box(12, 4, 4, 13, 6, 5),
            Block.box(3, 4, 4, 4, 6, 5),
            Block.box(4, 4, 3, 5, 6, 4),
            Block.box(3, 2, 2, 5, 4, 3),
            Block.box(3, 2, 13, 5, 4, 14),
            Block.box(11, 2, 13, 13, 4, 14),
            Block.box(11, 2, 2, 13, 4, 3),
            Block.box(13, 2, 3, 14, 4, 5),
            Block.box(13, 2, 11, 14, 4, 13),
            Block.box(2, 2, 11, 3, 4, 13),
            Block.box(2, 2, 3, 3, 4, 5),
            Block.box(11, 4, 3, 12, 6, 4),
            Block.box(13, 4, 5, 14, 6, 11),
            Block.box(5, 4, 2, 11, 6, 3),
            Block.box(5, 2, 1, 11, 4, 2),
            Block.box(5, 4, 13, 11, 6, 14),
            Block.box(5, 2, 14, 11, 4, 15));

    public ThrusterBaseBlock(Properties properties, ThrusterTier tier) {
        super(properties);
        this.tier = tier;
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return simpleCodec(p -> new ThrusterBaseBlock(p, tier));
    }

    /** What its tier gives (Dec 10). */
    @Override
    public void appendHoverText(net.minecraft.world.item.ItemStack stack, net.minecraft.world.item.Item.TooltipContext context,
                                java.util.List<net.minecraft.network.chat.Component> tooltip, net.minecraft.world.item.TooltipFlag flag) {
        net.minecraft.ChatFormatting grey = net.minecraft.ChatFormatting.GRAY;
        tooltip.add(net.minecraft.network.chat.Component.literal("Tier " + tier.number + ": " + tier.material).withStyle(net.minecraft.ChatFormatting.GOLD));
        tooltip.add(net.minecraft.network.chat.Component.literal(String.format("Thrust x%s with a Thruster Top on it",
                fmt(tier.thrust))).withStyle(grey));
        tooltip.add(net.minecraft.network.chat.Component.literal(String.format("Gimbal ±%s°", fmt(tier.gimbalDeg))).withStyle(grey));
        tooltip.add(net.minecraft.network.chat.Component.literal(String.format("Thrust in space x%s", fmt(tier.space))).withStyle(grey));
        tooltip.add(net.minecraft.network.chat.Component.literal(String.format("Fuel use x%.2f (no fuel yet)", tier.fuel)).withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    /** Drawn by its renderer (swung by the gimbal), not as a fixed model. */
    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.ENTITYBLOCK_ANIMATED;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ThrusterBaseBlockEntity(pos, state);
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }
}
