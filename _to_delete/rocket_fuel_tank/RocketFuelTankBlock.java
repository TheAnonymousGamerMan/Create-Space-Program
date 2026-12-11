package com.spacemod.content;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.neoforge.fluids.FluidUtil;

import javax.annotation.Nullable;

/**
 * Rocket Fuel Tank (Dec 11): holds 8,000 mB of Rocket Fuel and nothing else. Fill it with pipes or
 * a bucket (right-click). Unlike a Create Fluid Tank its fuel has weight: FILL (0..8, one step per
 * 1,000 mB) picks the block's Sable mass (data/spacemod/physics_block_properties/rocket_fuel_tank.json:
 * 1 empty, +0.5 a step, 5 full), so a ship gets lighter as it burns (the rocket equation; see Fuel).
 * Its comparator output follows FILL.
 */
public class RocketFuelTankBlock extends BaseEntityBlock {
    public static final MapCodec<RocketFuelTankBlock> CODEC = simpleCodec(RocketFuelTankBlock::new);
    public static final IntegerProperty FILL = IntegerProperty.create("fill", 0, 8);
    public static final int CAPACITY = 8000;
    /** Mass of 1 mB of Rocket Fuel in this tank (matches the json: 0.5 per 1,000 mB). */
    public static final double MASS_PER_MB = 0.0005;

    public RocketFuelTankBlock(Properties props) {
        super(props);
        registerDefaultState(stateDefinition.any().setValue(FILL, 0));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> b) {
        b.add(FILL);
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new RocketFuelTankBlockEntity(pos, state);
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player,
                                              InteractionHand hand, BlockHitResult hit) {
        if (FluidUtil.getFluidHandler(stack).isEmpty()) return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        if (level.isClientSide) return ItemInteractionResult.SUCCESS;
        return FluidUtil.interactWithFluidHandler(player, hand, level, pos, hit.getDirection())
                ? ItemInteractionResult.CONSUME : ItemInteractionResult.FAIL;
    }

    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        return Math.round(state.getValue(FILL) * 15 / 8.0f);
    }

    @Override
    public void appendHoverText(ItemStack stack, net.minecraft.world.item.Item.TooltipContext context,
                                java.util.List<net.minecraft.network.chat.Component> tooltip, net.minecraft.world.item.TooltipFlag flag) {
        tooltip.add(net.minecraft.network.chat.Component.literal(String.format("Holds %,d mB of Rocket Fuel", CAPACITY))
                .withStyle(net.minecraft.ChatFormatting.GRAY));
        tooltip.add(net.minecraft.network.chat.Component.literal("Its fuel has weight: 1 empty, 5 full")
                .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
    }
}
