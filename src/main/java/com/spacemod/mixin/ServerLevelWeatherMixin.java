package com.spacemod.mixin;

import com.spacemod.weather.Weather;
import com.spacemod.weather.WeatherConfig;
import com.spacemod.weather.WeatherLocal;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The server's per-chunk weather by the local weather (Nov 29):
 * <ul>
 * <li>tickChunk, lightning: vanilla strikes only while the whole world thunders, 1 in 100,000 per
 *     chunk per tick. Here: where the chunk's local weather is a storm, 1 in lightningRarity; the
 *     strike's spot must still be raining (isRainingAt, local).</li>
 * <li>tickPrecipitation, snow cover and filling cauldrons: where the column's local weather is wet
 *     (vanilla: the world-wide rain). Snow settling, water freezing (only below -8 C) and
 *     (Nov 30) snow and ice melting go by the local air (LocalSnow), not the biome.</li>
 * </ul>
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelWeatherMixin {
    @Redirect(method = "tickChunk", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isRaining()Z"))
    private boolean spacemod$chunkRain(ServerLevel self, LevelChunk chunk, int randomTickSpeed) {
        if (Weather.of(self) == null) return self.isRaining();
        WeatherLocal l = WeatherLocal.at(self, chunk.getPos().getMiddleBlockX(), chunk.getPos().getMiddleBlockZ());
        return l != null && l.wet();
    }

    @Redirect(method = "tickChunk", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isThundering()Z"))
    private boolean spacemod$chunkThunder(ServerLevel self, LevelChunk chunk, int randomTickSpeed) {
        if (Weather.of(self) == null) return self.isThundering();
        WeatherLocal l = WeatherLocal.at(self, chunk.getPos().getMiddleBlockX(), chunk.getPos().getMiddleBlockZ());
        return l != null && l.storm();
    }

    @ModifyConstant(method = "tickChunk", constant = @Constant(intValue = 100000))
    private int spacemod$lightningChance(int vanilla) {
        return Weather.of((ServerLevel) (Object) this) != null ? WeatherConfig.LIGHTNING_RARITY.get() : vanilla;
    }

    /** Snow settles by the local air, not the biome (LocalSnow, Nov 30). */
    @Redirect(method = "tickPrecipitation", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/Biome;shouldSnow(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean spacemod$localSnow(net.minecraft.world.level.biome.Biome biome, net.minecraft.world.level.LevelReader level, BlockPos pos) {
        ServerLevel self = (ServerLevel) (Object) this;
        if (Weather.of(self) == null) return biome.shouldSnow(level, pos);
        return com.spacemod.weather.LocalSnow.shouldSnow(self, pos);
    }

    /** Water freezes by the local air, but only in hard frost, like sea water (LocalSnow.FREEZE_BELOW, -8 C). */
    @Redirect(method = "tickPrecipitation", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/Biome;shouldFreeze(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean spacemod$localFreeze(net.minecraft.world.level.biome.Biome biome, net.minecraft.world.level.LevelReader level, BlockPos pos) {
        ServerLevel self = (ServerLevel) (Object) this;
        if (Weather.of(self) == null) return biome.shouldFreeze(level, pos);
        return com.spacemod.weather.LocalSnow.shouldFreeze(self, pos);
    }

    /** The same visit melts snow and ice the local air no longer holds. */
    @org.spongepowered.asm.mixin.injection.Inject(method = "tickPrecipitation", at = @At("HEAD"))
    private void spacemod$melt(BlockPos pos, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        ServerLevel self = (ServerLevel) (Object) this;
        if (Weather.of(self) != null) com.spacemod.weather.LocalSnow.melt(self, pos);
    }

    @Redirect(method = "tickPrecipitation", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isRaining()Z"))
    private boolean spacemod$columnRain(ServerLevel self, BlockPos pos) {
        if (Weather.of(self) == null) return self.isRaining();
        WeatherLocal l = WeatherLocal.at(self, pos);
        return l != null && l.wet();
    }
}
