package com.spacemod.mixin;

import com.spacemod.weather.Weather;
import com.spacemod.weather.WeatherLocal;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.ServerLevelAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Monsters spawn as under thunder (darker) only where the local weather is a storm (Nov 29). */
@Mixin(Monster.class)
public abstract class MonsterThunderMixin {
    @Redirect(method = "isDarkEnoughToSpawn", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isThundering()Z"))
    private static boolean spacemod$localThunder(ServerLevel level, ServerLevelAccessor accessor, BlockPos pos, RandomSource random) {
        if (Weather.of(level) == null) return level.isThundering();
        WeatherLocal l = WeatherLocal.at(level, pos);
        return l != null && l.storm();
    }
}
