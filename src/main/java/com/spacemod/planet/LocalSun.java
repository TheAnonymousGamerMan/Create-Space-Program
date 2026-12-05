package com.spacemod.planet;

import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/**
 * Day and night where you are. On a round planet they depend on the place (the client's sky
 * already follows this, LocalSky), while vanilla keeps one clock for the whole world
 * (Level.isDay, getSkyDarken, getDayTime). Server side, from the planet's geometry and the same Sun
 * as the sky. Used for undead burning, light levels (monster spawning, spiders, endermen), beds,
 * phantoms and villager schedules.
 */
public final class LocalSun {
    private LocalSun() {}

    /** The Sun's body-fixed direction, worked out once per level and tick. */
    private static final java.util.Map<Level, Object[]> SUN = new java.util.WeakHashMap<>();

    private static D3 sun(Level level, double t) {
        Object[] c = SUN.get(level);
        if (c != null && (Double) c[0] == t) return (D3) c[1];
        D3 s = Celestial.sunBody(level.dimension(), t).normalize();
        SUN.put(level, new Object[]{t, s});
        return s;
    }

    @Nullable
    private static CubeSphere.V3 up(Level level, double x, double z) {
        Planet planet = Planets.round(level.dimension());
        if (planet == null) return null;
        Atlas a = Atlas.of(planet.circumference());
        return a.sphere().point(a.toCanonicalX(x), z).normalize();
    }

    /** Sine of the Sun's elevation above the horizon at (x, z), or NaN if this isn't a round planet. */
    public static double elevationSin(Level level, double x, double z) {
        CubeSphere.V3 up = up(level, x, z);
        if (up == null) return Double.NaN;
        if (Planets.isSun(level.dimension())) return 1.0; // on the Sun it is always noon (Nov 30)
        D3 s = sun(level, Celestial.time(level.getGameTime(), 0));
        return up.x() * s.x() + up.y() * s.y() + up.z() * s.z();
    }

    /** True / false where the Sun is up / down; null off round planets (use vanilla's clock). */
    @Nullable
    public static Boolean isDayAt(Level level, double x, double z) {
        double s = elevationSin(level, x, z);
        return Double.isNaN(s) ? null : s > 0.05; // about 3 degrees up: vanilla's "day" starts a little after sunrise
    }

    /**
     * Vanilla's sky darkening (0 = noon .. 11 = night) for this place: Level.updateSkyBrightness's
     * formula with the local Sun's height in place of cos(time of day); rain and thunder from the local
     * weather (WeatherLocal) on planets that have it.
     * Off round planets: the level's own.
     */
    public static int skyDarken(Level level, double x, double z) {
        double s = elevationSin(level, x, z);
        if (Double.isNaN(s)) return level.getSkyDarken();
        // rain and thunder at this place: the local weather where there is one (Nov 29), else vanilla's
        double rainLevel = level.getRainLevel(1.0F), thunderLevel = level.getThunderLevel(1.0F);
        com.spacemod.weather.WeatherLocal w = com.spacemod.weather.WeatherLocal.applies(level) ? com.spacemod.weather.WeatherLocal.at(level, x, z) : null;
        if (w != null) {
            rainLevel = w.rain();
            thunderLevel = w.thunder() * w.rain(); // vanilla's thunder level is scaled by the rain level too
        }
        double rain = 1.0 - rainLevel * 5.0F / 16.0F;
        double thunder = 1.0 - thunderLevel * 5.0F / 16.0F;
        double sun = 0.5 + 2.0 * Math.max(-0.25, Math.min(0.25, s));
        return (int) ((1.0 - sun * rain * thunder) * 11.0);
    }

    /**
     * Local time of day in vanilla ticks (0 = sunrise, 6000 = noon, 12000 = sunset, 18000 =
     * midnight), from the Sun's hour angle here (the angle round the planet's axis between this
     * place's meridian and the Sun's). Off round planets: the level's day time. At a pole there is
     * no meridian; then it is noon or midnight by whether the Sun is up.
     */
    public static long dayTime(Level level, double x, double z) {
        CubeSphere.V3 up = up(level, x, z);
        if (up == null) return level.getDayTime();
        if (Planets.isSun(level.dimension())) return 6000 + (level.getDayTime() / 24000L) * 24000L;
        double t = Celestial.time(level.getGameTime(), 0);
        double h = hourAngle(up, sun(level, t));
        if (Double.isNaN(h)) return elevationSin(level, x, z) > 0 ? 6000 : 18000;
        // which way the hour angle runs: from the Sun a minute later (the planet turns one way only)
        double later = hourAngle(up, Celestial.sunBody(level.dimension(), t + 60).normalize());
        double d = later - h;
        if (d > Math.PI) d -= 2 * Math.PI;
        if (d < -Math.PI) d += 2 * Math.PI;
        if (d < 0) h = -h;
        long ticks = Math.round(6000 + h / (2 * Math.PI) * 24000);
        return Math.floorMod(ticks, 24000L) + (level.getDayTime() / 24000L) * 24000L; // keep vanilla's day count
    }

    /** Signed angle about the planet's axis (body-fixed +Y) from this place's meridian to the Sun's; NaN at a pole. */
    private static double hourAngle(CubeSphere.V3 up, D3 sun) {
        double ux = up.x(), uz = up.z(), sx = sun.x(), sz = sun.z();
        if (Math.hypot(ux, uz) < 1e-6 || Math.hypot(sx, sz) < 1e-9) return Double.NaN;
        return Math.atan2(ux * sz - uz * sx, ux * sx + uz * sz);
    }
}
