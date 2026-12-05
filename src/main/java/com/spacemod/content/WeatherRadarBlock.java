package com.spacemod.content;

import com.simibubi.create.content.kinetics.base.KineticBlock;
import com.simibubi.create.foundation.block.IBE;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

import java.util.function.Consumer;

/**
 * Weather Radar: a Create kinetic block driven by a shaft from below. While it turns it sweeps
 * the whole planet's weather; right-click opens its scope (client side). A comparator reads the
 * weather at the radar: 0 dry, 1-11 rain or snow by intensity, 12-15 a storm by thunder.
 * Its redstone warning (W5, set on the scope's Warnings tab) powers every side but the shaft
 * below: 15 the hazard observed within the radius now, 1-14 forecast within the lead time (14
 * minus the whole weather hours until it is expected), 0 neither. Rotation only spins the dish.
 * Stress impact per RPM is set in the weather config (radarStress).
 */
public class WeatherRadarBlock extends KineticBlock implements IBE<WeatherRadarBlockEntity> {
    /** Set by the client mod: opens the radar's scope for the block at this position. */
    public static Consumer<BlockPos> openScreen = p -> {};

    public WeatherRadarBlock(Properties props) {
        super(props);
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
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (level.isClientSide) openScreen.accept(pos);
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    protected boolean isSignalSource(BlockState state) {
        return true;
    }

    /** The warning's output, to every side but the shaft below (asked by the block below with direction UP). */
    @Override
    protected int getSignal(BlockState state, net.minecraft.world.level.BlockGetter level, BlockPos pos, Direction direction) {
        if (direction == Direction.UP) return 0;
        return level.getBlockEntity(pos) instanceof WeatherRadarBlockEntity be ? be.warningOutput() : 0;
    }

    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof WeatherRadarBlockEntity be ? be.signal() : 0;
    }

    @Override
    public Class<WeatherRadarBlockEntity> getBlockEntityClass() {
        return WeatherRadarBlockEntity.class;
    }

    @Override
    public BlockEntityType<? extends WeatherRadarBlockEntity> getBlockEntityType() {
        return SpaceBlocks.WEATHER_RADAR_BE.get();
    }
}
