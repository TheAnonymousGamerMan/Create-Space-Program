package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

/**
 * Cloud density anywhere in a planet's air, from the weather grid: the one cloud model every
 * renderer reads (the blocky clouds near you, the shell seen from orbit, the map overlay, and later
 * a smooth volumetric renderer), so they all show the same clouds in the same places.
 *
 * <p>Per column (a direction on the planet) the weather gives cloud cover, rain and thunder; rain
 * always comes with at least as much cover, so it never rains from a clear sky. From those:
 * <ul>
 *   <li>broad layers where cover is high (a deck from the base to about two thirds of the way up),</li>
 *   <li>scattered clouds where it is partial (puffs whose share of the sky follows the cover),</li>
 *   <li>storm towers where it thunders: some columns of a storm climb to the storm top.</li>
 * </ul>
 * Detail comes from 3D noise taken at the point's real position on the sphere (direction x
 * radius), so it has no seams at cube edges or corners. The detail drifts with the local wind by
 * "flow noise": two copies of the noise slide with the wind, each restarting while the other
 * carries the picture, so it moves continuously without being smeared. All of it depends only on
 * the weather fields, the game time and a fixed seed, so every player sees the same clouds.
 *
 * <p>Thread-safe: everything is read-only (callers give their own scratch Column).
 */
public final class CloudField {
    private CloudField() {}

    /**
     * Cloud heights (absolute Y): the highest a base sits, the top of a full deck, how high storm
     * towers reach; and how far above the ground the base sits per degree of temperature/dewpoint
     * spread (humid air: low cloud, down to the ground as fog).
     */
    public record Layer(double base, double top, double stormTop, double basePerDegree) {
        public Layer(double base, double top, double stormTop) { this(base, top, stormTop, 5.0); }
    }

    /**
     * The weather fields clouds are made from. rain is 0..1 intensity; wind (wx, wy, wz) is the
     * body-fixed tangent wind in radians per weather hour; radius in blocks.
     */
    public record Fields(CubeGrid g, float[] cover, float[] rain, float[] thunder, float[] wx, float[] wy, float[] wz,
                         double radius, double seaLevel, long seed,
                         float[] temp, float[] dew, float[] fog, float[] fogDepth, float[] ground) {
        /** Without humidity or fog (cloud bases at the layer's base, no fog). */
        public Fields(CubeGrid g, float[] cover, float[] rain, float[] thunder, float[] wx, float[] wy, float[] wz,
                      double radius, double seaLevel, long seed) {
            this(g, cover, rain, thunder, wx, wy, wz, radius, seaLevel, seed, null, null, null, null, null);
        }
    }

    /** One column's clouds (scratch, reused by the caller). */
    public static final class Column {
        public double cover, rain, thunder, storm, base, top;
        /** ground height (Y), temperature/dewpoint spread (deg C), fog (0..1) and the fog's top (Y) */
        public double ground, spread = 99, fog, fogTop;
        /** drift of the detail, blocks per second, body-fixed */
        public double ux, uy, uz;
        public boolean any;
        final int[] cells = new int[9];
        final double[] w = new double[9];
    }

    /** Real seconds per weather hour (WeatherSim's unit): wind in rad/h x radius / this = blocks/s. */
    static final double SECONDS_PER_HOUR = 50.0;
    /** Flow-noise period (s): each copy of the noise slides at most this long before it restarts. */
    static final double FLOW_PERIOD = 240.0;
    /** Detail scale (blocks) of the first noise octave; towers are chosen on a coarser one. */
    static final double SCALE = 72.0, TOWER_SCALE = 180.0;

    /** Fills a column from the fields at a unit direction. */
    public static void column(Fields f, V3 d, Layer layer, Column c) {
        int n = f.g().weights(d, c.cells, c.w);
        double cov = 0, rain = 0, th = 0, wx = 0, wy = 0, wz = 0, spread = 0, fog = 0, depth = 0, ground = 0;
        boolean air = f.temp() != null;
        for (int i = 0; i < n; i++) {
            int k = c.cells[i];
            double w = c.w[i];
            if (air) {
                spread += w * (f.temp()[k] - f.dew()[k]);
                fog += w * f.fog()[k];
                depth += w * f.fogDepth()[k];
                ground += w * f.ground()[k];
            }
            cov += w * f.cover()[k];
            rain += w * f.rain()[k];
            th += w * f.thunder()[k];
            wx += w * f.wx()[k];
            wy += w * f.wy()[k];
            wz += w * f.wz()[k];
        }
        rain = clamp01(rain);
        cov = Math.max(clamp01(cov), Math.min(1, rain * 1.3)); // rain implies cloud
        if (rain > 0.05) cov = Math.max(cov, Math.min(1, 0.4 + rain * 1.2)); // even drizzle falls from a fairly full sky
        double storm = smooth(0.35, 0.75, th) * Math.min(1, cov / 0.6);
        c.cover = cov;
        c.rain = rain;
        c.thunder = clamp01(th);
        c.storm = storm;
        c.ground = f.seaLevel() + ground;
        c.spread = air ? Math.max(0, spread) : 99;
        c.fog = air ? clamp01(fog) : 0;
        c.fogTop = c.ground + (c.fog > 0.02 ? depth : 0);
        c.any = cov > 0.02 || c.fog > 0.02;
        double k = f.radius() / SECONDS_PER_HOUR;
        c.ux = wx * k;
        c.uy = wy * k;
        c.uz = wz * k;
        // heights: rain lowers the base a little; the deck thickens with cover; in a storm some
        // columns (chosen by coarse noise, so towers are scattered through it) reach the storm top
        // the base: where rising air would saturate (about basePerDegree blocks above the ground per
        // degree of spread), never higher than the layer's base; humid air brings it right down
        double base = Math.min(layer.base() - 8 * rain, c.ground + Math.max(12, layer.basePerDegree() * c.spread));
        // the deck's depth (thicker with more cover) is measured from where the base really is
        double top = Math.min(layer.stormTop(), base + (layer.top() - layer.base()) * (0.35 + 0.65 * cov));
        if (storm > 0) {
            double R = f.radius();
            double tower = noise(f.seed() ^ 0x70E7L, d.x() * R / TOWER_SCALE, d.y() * R / TOWER_SCALE, d.z() * R / TOWER_SCALE);
            top += (layer.stormTop() - top) * storm * smooth(0.45, 0.7, tower);
        }
        c.base = base;
        c.top = Math.max(base + 4, top);
    }

    /**
     * Cloud and fog density (0..1; the blocky clouds draw where it is over 0.5) at a direction and
     * height, at a time in seconds (game ticks / 20): the larger of the two, so where fog and
     * cloud meet they never count twice.
     */
    public static double density(Fields f, Column c, V3 d, double y, double seconds) {
        double[] cf = new double[2];
        densities(f, c, d, y, seconds, cf);
        return Math.max(cf[0], cf[1]);
    }

    /** Cloud density into out[0] and fog density into out[1] (each 0..1). */
    public static void densities(Fields f, Column c, V3 d, double y, double seconds, double[] out) {
        out[0] = 0;
        out[1] = 0;
        boolean inCloud = c.cover > 0.02 && y > c.base && y < c.top;
        boolean inFog = c.fog > 0.02 && y < c.fogTop && y > c.ground - 6;
        if (!inCloud && !inFog) return;
        double r = rank(f, c, d, y, seconds);
        if (inCloud) {
            double v = (y - c.base) / (c.top - c.base);
            // rounded bottoms and tops; storm towers stay full higher up (anvils)
            double shape = smooth(0.0, 0.12, v) * (1 - smooth(0.62 + 0.25 * c.storm, 1.0, v));
            // over 0.5 where the rank beats the uncovered share; thinner towards the rounded bottom and top
            out[0] = clamp01(0.5 + 2.0 * (r - (1 - c.cover)) - 1.2 * (1 - shape));
        }
        if (inFog) {
            // fog fills from the ground up to its top, thinning over the top third
            double depth = Math.max(3, c.fogTop - c.ground);
            double shape = smooth(0.0, 1.0, (c.fogTop - y) / Math.max(3, depth * 0.35));
            out[1] = clamp01(0.5 + 2.0 * (r - (1 - c.fog)) - 1.2 * (1 - shape));
        }
    }

    /** The detail noise as a roughly uniform rank (0..1), drifting with the wind (flow noise). */
    private static double rank(Fields f, Column c, V3 d, double y, double seconds) {
        double R = f.radius() + (y - f.seaLevel());
        double px = d.x() * R, py = d.y() * R, pz = d.z() * R;
        // flow noise: two copies sliding with the wind, half a period apart
        double ph = seconds / FLOW_PERIOD;
        double a = ph - Math.floor(ph), b = a + 0.5 - Math.floor(a + 0.5);
        double wa = 1 - Math.abs(2 * a - 1);
        double na = fbm(f.seed(), px - c.ux * a * FLOW_PERIOD, py - c.uy * a * FLOW_PERIOD, pz - c.uz * a * FLOW_PERIOD);
        double nb = fbm(f.seed() ^ 0x9E37L, px - c.ux * b * FLOW_PERIOD, py - c.uy * b * FLOW_PERIOD, pz - c.uz * b * FLOW_PERIOD);
        double nz = na * wa + nb * (1 - wa);
        // noise -> roughly uniform rank, so "cover" is close to the share of sky clouded
        return clamp01((nz - 0.5) * 2.6 + 0.5);
    }

    /** How dark a cloud is (0 white .. 1 black) from its column and height: storms, rain and depth below the top darken it. */
    public static double darkness(Column c, double y) {
        double v = c.top > c.base ? clamp01((y - c.base) / (c.top - c.base)) : 1;
        return clamp01(0.12 * c.cover + 0.45 * c.storm + 0.25 * c.rain + 0.25 * (1 - v) * c.cover);
    }

    // ------------------------------------------------------------------ noise

    /** Three octaves of value noise, 0..1, at a point in blocks. */
    static double fbm(long seed, double x, double y, double z) {
        double s = 1.0 / SCALE;
        double n = 0.5 * noise(seed, x * s, y * s, z * s)
                + 0.3 * noise(seed + 1, x * s * 2.03, y * s * 2.03, z * s * 2.03)
                + 0.2 * noise(seed + 2, x * s * 4.11, y * s * 4.11, z * s * 4.11);
        return n;
    }

    /** Smooth value noise on the integer lattice, 0..1. */
    static double noise(long seed, double x, double y, double z) {
        double fx = Math.floor(x), fy = Math.floor(y), fz = Math.floor(z);
        long ix = (long) fx, iy = (long) fy, iz = (long) fz;
        double tx = x - fx, ty = y - fy, tz = z - fz;
        tx = tx * tx * (3 - 2 * tx);
        ty = ty * ty * (3 - 2 * ty);
        tz = tz * tz * (3 - 2 * tz);
        double c000 = hash(seed, ix, iy, iz), c100 = hash(seed, ix + 1, iy, iz);
        double c010 = hash(seed, ix, iy + 1, iz), c110 = hash(seed, ix + 1, iy + 1, iz);
        double c001 = hash(seed, ix, iy, iz + 1), c101 = hash(seed, ix + 1, iy, iz + 1);
        double c011 = hash(seed, ix, iy + 1, iz + 1), c111 = hash(seed, ix + 1, iy + 1, iz + 1);
        double x00 = c000 + (c100 - c000) * tx, x10 = c010 + (c110 - c010) * tx;
        double x01 = c001 + (c101 - c001) * tx, x11 = c011 + (c111 - c011) * tx;
        double y0 = x00 + (x10 - x00) * ty, y1 = x01 + (x11 - x01) * ty;
        return y0 + (y1 - y0) * tz;
    }

    private static double hash(long seed, long x, long y, long z) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (z * 0x165667B19E3779F9L);
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        h *= 0xC4CEB9FE1A85EC53L;
        h ^= h >>> 33;
        return (h >>> 11) * 0x1.0p-53;
    }

    static double smooth(double a, double b, double x) {
        double t = clamp01((x - a) / (b - a));
        return t * t * (3 - 2 * t);
    }

    static double clamp01(double v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }
}
