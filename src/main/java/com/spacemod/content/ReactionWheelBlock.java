package com.spacemod.content;

import com.mojang.serialization.MapCodec;
import com.spacemod.flight.FlightConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import javax.annotation.Nullable;

/**
 * Reaction Wheel (Dec 11): extra turning for a ship. Each one on a ship adds wheelTorque to the
 * Flight Computer's own (weak) computerTorque, so a heavier ship needs more of them to turn as fast
 * (its angular acceleration is torque / moment of inertia, up to turnAcceleration). Needs no power;
 * any side up.
 */
public class ReactionWheelBlock extends BaseEntityBlock {
    public static final MapCodec<ReactionWheelBlock> CODEC = simpleCodec(ReactionWheelBlock::new);

    public ReactionWheelBlock(Properties props) {
        super(props);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ReactionWheelBlockEntity(pos, state);
    }

    @Override
    public void appendHoverText(net.minecraft.world.item.ItemStack stack, net.minecraft.world.item.Item.TooltipContext context,
                                java.util.List<net.minecraft.network.chat.Component> tooltip, net.minecraft.world.item.TooltipFlag flag) {
        double wheel = 40, computer = 35;
        try { wheel = FlightConfig.WHEEL_TORQUE.get(); computer = FlightConfig.COMPUTER_TORQUE.get(); } catch (Exception ignored) {} // server config not loaded (main menu)
        tooltip.add(net.minecraft.network.chat.Component.literal(String.format("Turning torque +%.0f (a Flight Computer alone: %.0f)", wheel, computer))
                .withStyle(net.minecraft.ChatFormatting.GRAY));
        tooltip.add(net.minecraft.network.chat.Component.literal("Heavier ships need more to turn as fast")
                .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
    }
}
