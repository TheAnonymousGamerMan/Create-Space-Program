package com.spacemod.mixin;

import com.spacemod.SpaceMod;
import com.spacemod.weather.WeatherLocal;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Weather per place (Nov 29).
 * <ul>
 * <li>Space and the Moon: no rain or thunder at all (as since Nov 28).</li>
 * <li>Round planets with air: vanilla's one world-wide rain and thunder level is replaced. On the
 *     server it reads 0 (vanilla's own cycle no longer rains anywhere here); everything that should
 *     follow the weather at a place asks the local weather (WeatherLocal) instead, at its own call
 *     site. On the client it is the weather at the camera, so the sky, fog, lightmap and vanilla's
 *     rain and sound gates follow where you are.</li>
 * <li>isRainingAt(pos): the local weather at that column, then vanilla's own checks (open sky, top
 *     of the column, the biome's rain/snow/none; snow also where the local air is below freezing).
 *     Everything that asks it (wet entities, fire, farmland, leaves, fishing, tridents,
 *     conduits, lightning targets...) is local.</li>
 * </ul>
 */
@Mixin(Level.class)
public abstract class LevelWeatherMixin {
    @Unique
    private boolean spacemod$airless() {
        var id = ((Level) (Object) this).dimension().location();
        // Mars too: air, but no water weather (Nov 30)
        // the Nether too (Dec 5): air, but no rain (it has sky light now, so vanilla would run weather there)
        return id.equals(SpaceMod.id("space")) || id.equals(SpaceMod.id("moon")) || id.equals(SpaceMod.id("mars")) || id.equals(SpaceMod.id("sun"))
                || id.equals(net.minecraft.world.level.Level.NETHER.location())
                || id.equals(SpaceMod.id("io")) || id.equals(SpaceMod.id("europa")) || id.equals(SpaceMod.id("ganymede")) || id.equals(SpaceMod.id("callisto"))
                || id.equals(SpaceMod.id("titan")) || id.equals(SpaceMod.id("enceladus")) // Saturn's moons (Dec 6): no water weather
                || id.equals(SpaceMod.id("miranda")) || id.equals(SpaceMod.id("ariel")) || id.equals(SpaceMod.id("umbriel"))
                || id.equals(SpaceMod.id("titania")) || id.equals(SpaceMod.id("oberon")) // Uranus's moons (Dec 6)
                || id.equals(SpaceMod.id("triton")) // Neptune's (Dec 6)
                || id.equals(SpaceMod.id("pluto")) || id.equals(SpaceMod.id("charon")); // Pluto and Charon (Dec 6)
    }

    @Inject(method = "getRainLevel", at = @At("HEAD"), cancellable = true)
    private void spacemod$noRain(float partialTick, CallbackInfoReturnable<Float> cir) {
        if (spacemod$airless()) { cir.setReturnValue(0.0F); return; }
        Level self = (Level) (Object) this;
        if (!WeatherLocal.applies(self)) return;
        if (self.isClientSide) {
            float[] c = WeatherLocal.camera.at(self, partialTick);
            if (c != null) cir.setReturnValue(c[0]);
        } else if (com.spacemod.weather.Weather.of(self) != null) {
            cir.setReturnValue(0.0F);
        }
    }

    @Inject(method = "getThunderLevel", at = @At("HEAD"), cancellable = true)
    private void spacemod$noThunder(float partialTick, CallbackInfoReturnable<Float> cir) {
        if (spacemod$airless()) { cir.setReturnValue(0.0F); return; }
        Level self = (Level) (Object) this;
        if (!WeatherLocal.applies(self)) return;
        if (self.isClientSide) {
            float[] c = WeatherLocal.camera.at(self, partialTick);
            if (c != null) cir.setReturnValue(c[1]);
        } else if (com.spacemod.weather.Weather.of(self) != null) {
            cir.setReturnValue(0.0F);
        }
    }

    @Inject(method = "isRainingAt", at = @At("HEAD"), cancellable = true)
    private void spacemod$rainHere(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        Level self = (Level) (Object) this;
        if (spacemod$airless()) { cir.setReturnValue(false); return; }
        if (!WeatherLocal.applies(self)) return;
        if (!self.isClientSide && com.spacemod.weather.Weather.of(self) == null) return; // not running: vanilla
        WeatherLocal l = WeatherLocal.at(self, pos);
        if (l == null || !l.wet() || l.snow()) { cir.setReturnValue(false); return; }
        if (!self.canSeeSky(pos) || self.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos).getY() > pos.getY()) { cir.setReturnValue(false); return; }
        cir.setReturnValue(self.getBiome(pos).value().getPrecipitationAt(pos) == Biome.Precipitation.RAIN);
    }
}
