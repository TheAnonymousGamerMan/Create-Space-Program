package com.spacemod.orbit;

/**
 * The one celestial model everything shares: simulation time, the planet's rotation, and where
 * the sun (the star) and the moon are, seen from the planet's centre.
 *
 * Frames. The planet's inertial frame (as in PlanetFrame): centre at the origin, pole +Y, not
 * rotating. The body-fixed frame (CubeSphere points, the world itself) turns about +Y by
 * {@link #rotationAngle} relative to it (east = growing longitude). The orbital physics uses
 * the same rate (Flight.frame), so ground, ships, sky and globe all turn together.
 *
 * Time. {@link #time}: game ticks / 20, the same clock as the orbital physics (Flight.time).
 * Vanilla's day time (/time set) is not used: it is a separate, world-wide gameplay clock.
 *
 * Day length. A solar day (noon to noon at one place) is {@link #SOLAR_DAY_SECONDS} = 1200 s,
 * the agreed 20-minute Minecraft day. Rotation relative to the stars (sidereal) is what the
 * physics turns by. Without revolution around the star the two are equal. Once the planet orbits
 * its star (prograde, year Y seconds) the sun drifts east by 360 degrees per year, so to keep a
 * 20-minute solar day the planet must turn a little faster:
 *     1 / P_sidereal = 1 / P_solar + 1 / Y        ({@link #siderealRotationRate})
 * (e.g. a 20-day year: P_sidereal = 1142.9 s). PlanetFrame then takes that rate, and the star
 * direction comes from the planet's position on its orbit ({@link #star}).
 *
 * The sun and moon directions are behind {@link Ephemeris}; they now come from {@link SolarSystem}
 * (the Overworld's orbit around the Sun, the Moon's inclined orbit). The fixed star and the
 * placeholder moon are kept for tests.
 */
public final class Celestial {
    private Celestial() {}

    public static final double SOLAR_DAY_SECONDS = 1200.0;
    /** Length of the year in seconds (the Overworld's orbital period around the Sun). */
    public static double yearSeconds = SolarSystem.YEAR_SECONDS;

    /**
     * The solar system the sky follows. Starts at the default world size; replaced when the world's
     * Overworld size is known ({@link #useSystem}), because the Moon's orbit scales with it.
     */
    private static volatile SolarSystem system = SolarSystem.of(SolarSystem.DEFAULT_CIRCUMFERENCE);

    public static SolarSystem system() {
        return system;
    }

    public static void useSystem(SolarSystem s) {
        system = s;
        yearSeconds = SolarSystem.YEAR_SECONDS;
    }

    /** A direction from the planet's centre (unit vector, planet inertial frame) as a function of time. */
    public interface Ephemeris {
        D3 direction(double t);
    }

    /**
     * Temporary star: a fixed direction in the planet's equatorial plane. At t = 0 it is over
     * longitude 0 (noon there); the planet turns under it once per solar day.
     */
    public static final Ephemeris FIXED_STAR = t -> new D3(1, 0, 0);

    /**
     * Temporary moon: a circular orbit of its own (not "opposite the sun"), inclined 5 degrees,
     * prograde, period 8 solar days (vanilla's lunar cycle), so its phase follows from where it is
     * relative to the sun. To be replaced by the real moon's orbit.
     */
    public static final Ephemeris PLACEHOLDER_MOON = new Ephemeris() {
        static final double PERIOD = 8 * SOLAR_DAY_SECONDS, INCLINATION = Math.toRadians(5.0), START = Math.toRadians(150.0);

        @Override
        public D3 direction(double t) {
            double a = START + 2 * Math.PI * t / PERIOD;
            double c = Math.cos(a), s = Math.sin(a);
            return new D3(c, s * Math.sin(INCLINATION), s * Math.cos(INCLINATION));
        }
    };

    /** The Sun seen from the Overworld's centre, from the Overworld's orbit (Overworld inertial axes). */
    public static final Ephemeris SYSTEM_STAR = t -> {
        SolarSystem s = system;
        return s.overworld.toLocal(s.sun.position(t).sub(s.overworld.position(t))).normalize();
    };

    /** The Moon seen from the Overworld's centre, from its real orbit. */
    public static final Ephemeris SYSTEM_MOON = t -> {
        SolarSystem s = system;
        return s.overworld.toLocal(s.moon.position(t).sub(s.overworld.position(t))).normalize();
    };

    public static Ephemeris star = SYSTEM_STAR;
    public static Ephemeris moon = SYSTEM_MOON;

    /** Simulation time in seconds (game ticks / 20), the orbital physics' clock. */
    public static double time(long gameTime, double partialTick) {
        return (gameTime + partialTick) / 20.0;
    }

    /** Rotation of the planet relative to the stars, rad/s. */
    public static double siderealRotationRate() {
        double r = 2 * Math.PI / SOLAR_DAY_SECONDS;
        if (Double.isFinite(yearSeconds) && yearSeconds > 0) r += 2 * Math.PI / yearSeconds;
        return r;
    }

    public static double rotationAngle(double t) {
        return siderealRotationRate() * t;
    }

    /**
     * The sidereal spin rate of the round planet in a dimension: the Moon's tidally locked rate
     * (its orbital rate) in the Moon dimension, otherwise the Overworld's. Server (Flight.frame)
     * and client (map, markers) must agree: Nov 28, the map put a Moon ship's ground marker on the
     * wrong side because the client turned it with the Overworld's rate.
     */
    public static double spinRate(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension) {
        SolarSystem.Body b = bodyOf(dimension);
        return b == system().overworld ? siderealRotationRate() : b.spinRate;
    }

    public static double rotationAngle(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, double t) {
        return spinRate(dimension) * t;
    }

    public static D3 toBody(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, D3 inertial, double t) {
        return inertial.turnY(-rotationAngle(dimension, t));
    }

    public static D3 toInertial(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, D3 body, double t) {
        return body.turnY(rotationAngle(dimension, t));
    }

    /** An inertial direction in the body-fixed (world) frame at time t. */
    public static D3 toBody(D3 inertial, double t) {
        return inertial.turnY(-rotationAngle(t));
    }

    /** Body-fixed frame -> inertial at time t. */
    public static D3 toInertial(D3 body, double t) {
        return body.turnY(rotationAngle(t));
    }

    public static D3 sunBody(double t) {
        return toBody(star.direction(t), t);
    }

    public static D3 moonBody(double t) {
        return toBody(moon.direction(t), t);
    }

    // ------------------------------------------------------------------ per-dimension sky

    /**
     * The body whose surface a dimension is (by the planet's name: Moon, Mars...); the Overworld for
     * the Overworld and anything that isn't a planet.
     */
    public static SolarSystem.Body bodyOf(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension) {
        SolarSystem s = system();
        if (dimension == null) return s.overworld;
        com.spacemod.planet.Planet p = com.spacemod.planet.Planets.get(dimension);
        if (p == null) return s.overworld;
        SolarSystem.Body b = s.byName(p.name());
        return b != null ? b : s.overworld; // the Sun's own surface is the Sun (Nov 30)
    }

    /**
     * The dimension of the other big body in the sky: the Moon from the Overworld, the Overworld
     * from anywhere else (from the Moon it hangs still; from Mars it is a small blue disc).
     */
    public static net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> otherDimension(
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension) {
        // Pluto and Charon (Dec 6): each the other's (locked face to face, each hangs still in the other's sky)
        SolarSystem.Body b = bodyOf(dimension);
        if (b == system().pluto) return com.spacemod.planet.Planets.CHARON.dimension();
        if (b == system().charon) return com.spacemod.planet.Planets.PLUTO.dimension();
        return b == system().overworld ? com.spacemod.planet.Planets.MOON.dimension() : net.minecraft.world.level.Level.OVERWORLD;
    }

    /** The body drawn as the other big body in a dimension's sky (otherDimension's body). */
    public static SolarSystem.Body otherBodyOf(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension) {
        SolarSystem.Body b = bodyOf(dimension);
        if (b == system().pluto) return system().charon;
        if (b == system().charon) return system().pluto;
        return b == system().overworld ? system().moon : system().overworld;
    }

    /** A canonical (solar-system) direction in a dimension's body-fixed frame. */
    public static D3 canonicalToBody(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, D3 v, double t) {
        return toBody(dimension, bodyOf(dimension).toLocal(v), t);
    }

    /** A dimension's body-fixed direction in the canonical (solar-system) frame. */
    public static D3 bodyToCanonical(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, D3 v, double t) {
        return bodyOf(dimension).fromLocal(toInertial(dimension, v, t));
    }

    /** The Sun seen from a dimension's planet, body-fixed. */
    public static D3 sunBody(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, double t) {
        SolarSystem.Body b = bodyOf(dimension);
        if (b == system.overworld) return sunBody(t);
        // on the Sun there is no direction to it: the pole, a placeholder (the sky and LocalSun light
        // the Sun from straight above everywhere, Nov 30)
        if (b == system.sun) return new D3(0, 1, 0);
        SolarSystem s = system;
        return canonicalToBody(dimension, s.sun.position(t).sub(b.position(t)).normalize(), t);
    }

    /**
     * The other big body seen from a dimension's planet, body-fixed: the Moon from the Overworld,
     * the Overworld from the Moon (tidally locked, so it hangs still over one longitude).
     */
    public static D3 otherBody(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, double t) {
        SolarSystem.Body b = bodyOf(dimension);
        if (b == system.overworld) return moonBody(t);
        return canonicalToBody(dimension, otherBodyOf(dimension).position(t).sub(b.position(t)).normalize(), t);
    }

    /**
     * The other big body seen from a point at body-fixed position {@code at} (metres from this
     * planet's centre, in its body frame): {unit direction x, y, z (body frame), angular radius}.
     * From where you really are, not from the planet's centre (Nov 29: leaving the Moon's sphere
     * of influence 2,450 m from it, the Moon was drawn as from the Overworld's centre, 8,800 m away,
     * and shrank to a quarter of its size).
     */
    public static double[] otherFrom(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, double t, D3 at) {
        SolarSystem.Body here = bodyOf(dimension), other = otherBodyOf(dimension);
        D3 rel = other.position(t).sub(here.position(t));
        D3 b = canonicalToBody(dimension, rel, t).sub(at);
        double d = Math.max(1e-6, b.length());
        double r = other.radius;
        return new double[]{b.x() / d, b.y() / d, b.z() / d, Math.asin(Math.min(1.0, r / d))};
    }

    /** Angular radius (radians) of the other big body seen from a dimension's planet. */
    public static double otherAngularRadius(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, double t) {
        SolarSystem.Body here = bodyOf(dimension), other = otherBodyOf(dimension);
        double d = other.position(t).sub(here.position(t)).length();
        double r = other.radius;
        return Math.asin(Math.min(1.0, r / d));
    }

    /**
     * Moon phase as vanilla numbers it (0 full, 1 waning gibbous, 2 last quarter, 3 waning crescent,
     * 4 new, 5 waxing crescent, 6 first quarter, 7 waxing gibbous), from the angle between the sun
     * and the moon as seen from the planet.
     */
    public static int moonPhase(double t) {
        D3 s = star.direction(t), m = moon.direction(t);
        double elongation = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, s.dot(m)))));
        int k = (int) Math.round((180.0 - elongation) / 45.0); // 0 full .. 4 new
        boolean waxing = s.cross(m).y() < 0; // moon east of (ahead of) the sun
        if (k == 0 || k == 4) return k;
        return waxing ? 8 - k : k;
    }
}
