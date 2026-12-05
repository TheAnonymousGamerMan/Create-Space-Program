package com.spacemod.weather;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.Atmosphere;
import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;

/**
 * The weather at a place (both sides). Gameplay asks here: on the server it reads the running
 * simulation (Weather), on the client the latest snapshots (WeatherClient, set through
 * {@link #client}). Null where there is no local weather: not a round planet with air, weather
 * off, or the first state not ready yet (callers then treat it as clear / vanilla).
 */
public record WeatherLocal(double rain, double cloud, double thunder, boolean snow, double temperature, double pressure,
                           double windEast, double windNorth) {

    public static final WeatherLocal CLEAR = new WeatherLocal(0, 0, 0, false, 15, 0, 0, 0);

    /** Is it raining (or snowing) enough to count here? */
    public boolean wet() {
        double threshold;
        try { threshold = WeatherConfig.RAIN_THRESHOLD.get(); } catch (IllegalStateException e) { threshold = 0.15; }
        return rain >= threshold;
    }

    public boolean storm() { return thunder >= 0.5 && wet(); }

    /** Client side lookup (set by the client mod). */
    public interface Source { @Nullable WeatherLocal at(Level level, double x, double z); }
    public static Source client = (l, x, z) -> null;

    /** Client: rain and thunder at the camera (smoothed), for vanilla's sky, fog, lightmap and rain gates; null = none. */
    public interface Camera { @Nullable float[] at(Level level, float partialTick); }
    public static Camera camera = (l, pt) -> null;

    @Nullable
    public static WeatherLocal at(Level level, double x, double z) {
        if (level.isClientSide) return client.at(level, x, z);
        Weather w = Weather.of(level);
        return w == null ? null : w.local(x, z);
    }

    @Nullable
    public static WeatherLocal at(Level level, BlockPos pos) {
        return at(level, pos.getX() + 0.5, pos.getZ() + 0.5);
    }

    /** True if this level has local weather at all (a round planet with air). */
    public static boolean applies(Level level) {
        Planet p = Planets.round(level.dimension());
        // water weather only where there is water: Mars has air but no clouds or rain (Nov 30)
        return p != null && Planets.hasWeather(level.dimension()) && Atmosphere.of(level.dimension()).any();
    }

    /** Body-fixed unit direction of a world position on a round planet. */
    public static V3 direction(Planet planet, double x, double z) {
        Atlas atlas = Atlas.of(planet.circumference());
        return atlas.sphere().point(atlas.toCanonicalX(x), z);
    }

    /** Samples a decoded field set at a direction (shared by server and client). */
    public static WeatherLocal sample(CubeGrid g, float[] precip, float[] cloud, float[] thunder, float[] temp, float[] pres,
                               float[] wx, float[] wy, float[] wz, double radius, V3 d) {
        int[] c = new int[9];
        double[] w = new double[9];
        int cnt = g.weights(d, c, w);
        double r = 0, cl = 0, th = 0, t = 0, p = 0;
        for (int i = 0; i < cnt; i++) {
            int k = c[i];
            r += w[i] * WeatherSim.intensity(precip[k]);
            cl += w[i] * cloud[k];
            th += w[i] * thunder[k];
            t += w[i] * temp[k];
            p += w[i] * pres[k];
        }
        // wind: each cell's 3D vector projected onto the tangent plane here, weighted
        V3 u = d.normalize();
        double vx = 0, vy = 0, vz = 0;
        for (int i = 0; i < cnt; i++) {
            int k = c[i];
            double[] pr = CubeGrid.project(wx[k], wy[k], wz[k], u.x(), u.y(), u.z());
            vx += w[i] * pr[0]; vy += w[i] * pr[1]; vz += w[i] * pr[2];
        }
        // east = u x Y (increasing longitude), north = east x u
        double ex = -u.z(), ez = u.x(), el = Math.max(1e-9, Math.hypot(ex, ez));
        ex /= el; ez /= el;
        double nx = -ez * u.y(), ny = ez * u.x() - ex * u.z(), nz = ex * u.y();
        // the surface wind (Nov 30, see SurfaceWind): blowing the way the weather's flow goes, as
        // strong as an Earth wind for the pressure gradient here, plus thunderstorm outflow (the
        // flow's own drift on a planet this small is only about a metre a second)
        double de = vx * ex + vz * ez, dn = vx * nx + vy * ny + vz * nz, dl = Math.hypot(de, dn);
        double speed = SurfaceWind.speed(SurfaceWind.gradient(g, pres, u, ex, ez, nx, ny, nz), th);
        double we = dl < 1e-12 ? 0 : de / dl * speed, wn = dl < 1e-12 ? 0 : dn / dl * speed;
        return new WeatherLocal(r, cl, th, t < 0.5, t, p, we, wn);
    }

}
