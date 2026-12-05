package com.spacemod.weather;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

/**
 * Snow and ice by the local weather (Nov 30, user: snow didn't stick to the ground; snow can now
 * fall outside snowy biomes, so it must be able to melt too).
 *
 * Vanilla's ServerLevel.tickPrecipitation (a random column of a chunk now and then) decides by the
 * biome's own temperature whether snow settles and water freezes; here that is the local air
 * (WeatherLocal, colder with height), and the same visit also melts what the air no longer holds:
 *  - snow settles where it is snowing here (vanilla's accumulation rule otherwise unchanged);
 *  - water freezes only in hard frost, below -8 C, like sea water (user, Nov 30: at -1 C it iced
 *    over far too much);
 *  - a snow layer melts where the air is above 1 C, faster the warmer it is and in rain;
 *  - ice melts back to water above 2 C.
 * Only on planets with the weather (Weather.of); elsewhere vanilla's rules stand.
 */
public final class LocalSnow {
    private LocalSnow() {}

    /** Degrees colder per block above sea level (about 3 C per 100 blocks: hills and mountains keep their snow). */
    public static final double LAPSE = 0.03;
    /** Water freezes below this (C). */
    public static final double FREEZE_BELOW = -8;

    /** The air temperature (C) at a block: the local weather's, less the lapse with height. */
    public static double airTemperature(ServerLevel level, BlockPos pos, WeatherLocal l) {
        return l.temperature() - LAPSE * Math.max(0, pos.getY() - level.getSeaLevel());
    }

    /** Whether snow settles at pos (an air or snow-layer block above the surface). */
    public static boolean shouldSnow(ServerLevel level, BlockPos pos) {
        WeatherLocal l = WeatherLocal.at(level, pos);
        if (l == null || !l.wet() || airTemperature(level, pos, l) >= 0.5) return false;
        if (pos.getY() < level.getMinBuildHeight() || pos.getY() >= level.getMaxBuildHeight()) return false;
        if (level.getBrightness(LightLayer.BLOCK, pos) >= 10) return false;
        BlockState s = level.getBlockState(pos);
        return (s.isAir() || s.is(Blocks.SNOW)) && Blocks.SNOW.defaultBlockState().canSurvive(level, pos);
    }

    /** Whether the water at pos (the surface block) freezes. */
    public static boolean shouldFreeze(ServerLevel level, BlockPos pos) {
        WeatherLocal l = WeatherLocal.at(level, pos);
        if (l == null || airTemperature(level, pos, l) >= FREEZE_BELOW) return false;
        if (pos.getY() < level.getMinBuildHeight() || pos.getY() >= level.getMaxBuildHeight()) return false;
        if (level.getBrightness(LightLayer.BLOCK, pos) >= 10) return false;
        BlockState s = level.getBlockState(pos);
        return level.getFluidState(pos).getType() == Fluids.WATER && s.getBlock() instanceof LiquidBlock;
    }

    /** At the same visit as tickPrecipitation: melt snow and ice the air no longer holds. */
    public static void melt(ServerLevel level, BlockPos random) {
        BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, random);
        WeatherLocal l = WeatherLocal.at(level, top);
        if (l == null) return;
        double t = airTemperature(level, top, l);
        if (t <= 1) return;
        boolean rain = l.wet() && !l.snow();
        BlockState s = level.getBlockState(top);
        if (s.is(Blocks.SNOW)) {
            double p = Math.min(1, (t - 1) / 4 + (rain ? 0.3 : 0));
            if (level.random.nextDouble() < p) {
                int layers = s.getValue(SnowLayerBlock.LAYERS);
                level.setBlockAndUpdate(top, layers > 1 ? s.setValue(SnowLayerBlock.LAYERS, layers - 1) : Blocks.AIR.defaultBlockState());
            }
            return;
        }
        BlockPos below = top.below();
        BlockState b = level.getBlockState(below);
        if (t > 2 && b.is(Blocks.ICE)) {
            double p = Math.min(1, (t - 2) / 6 + (rain ? 0.2 : 0));
            if (level.random.nextDouble() < p) level.setBlockAndUpdate(below, Blocks.WATER.defaultBlockState());
        }
    }
}
