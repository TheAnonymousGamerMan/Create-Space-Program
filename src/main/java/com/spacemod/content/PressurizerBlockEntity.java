package com.spacemod.content;

import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.spacemod.weather.Pressurizers;
import com.spacemod.weather.Weather;
import com.spacemod.weather.WeatherConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/** See PressurizerBlock: while turning (and not over-stressed) it tells the weather, once a second, where it is and how fast it turns. */
public class PressurizerBlockEntity extends KineticBlockEntity {
    private int timer;

    public PressurizerBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public PressurizerBlockEntity(BlockPos pos, BlockState state) {
        this(SpaceBlocks.PRESSURIZER_BE.get(), pos, state);
    }

    public int sign() {
        return getBlockState().getBlock() instanceof PressurizerBlock b ? b.sign : -1;
    }

    /** Running: turning and not over-stressed. */
    public boolean running() {
        return getSpeed() != 0 && !isOverStressed();
    }

    /** What it asks of the weather now (hPa): 0 when not running. */
    public double asks() {
        if (!running()) return 0;
        try {
            return Pressurizers.hpa(sign(), Math.abs(getSpeed()), WeatherConfig.PRESSURIZER_LOW.get(), WeatherConfig.PRESSURIZER_HIGH.get());
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (level == null || level.isClientSide) return;
        if (++timer < 20) return;
        timer = 0;
        if (!running()) return;
        double[] xz = WeatherRadarBlockEntity.worldXZ(level, worldPosition); // on a ship: where the ship is now
        Weather.reportPressurizer(level, worldPosition, sign(), Math.abs(getSpeed()), xz[0], xz[1]);
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        super.addToGoggleTooltip(tooltip, isPlayerSneaking);
        String kind = sign() < 0 ? "low" : "high";
        tooltip.add(Component.literal(running()
                ? String.format("    %s Pressurizer: asking for %+.1f hPa (pressurizers nearby add up; a low and a high cancel)", sign() < 0 ? "Low" : "High", asks())
                : "    Pressurizer: not running (give it rotation from below); its " + kind + " fills over a few hours"));
        return true;
    }
}
