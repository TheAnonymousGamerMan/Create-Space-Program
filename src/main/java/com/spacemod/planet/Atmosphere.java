package com.spacemod.planet;

import com.spacemod.flight.FlightConfig;
import com.spacemod.orbit.D3;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * A planet's air, for drag on spacecraft (Nov 29). One model everywhere: on the planet in any of
 * its cube faces, and in the space dimension about the same body, so density depends on nothing
 * but the height above the planet's sea-level sphere.
 *
 *   density(h) = rho0 * exp(-h / H) * taper(h),   taper = 1 - smoothstep(0.75 C, C, h)
 *
 * rho0 sea-level density, H scale height, C ceiling (FlightConfig "atmosphere"). The taper takes
 * it smoothly (no step, no kink) to exactly zero at the ceiling over the top quarter, so there is
 * no jump in acceleration crossing it. Below sea level the sea-level density is used.
 *
 * Drag: a = -k |u| u, k = 0.5 * density * Cd * A / m, u the velocity relative to the air (which
 * turns with the planet), A the frontal area (the ship's bounding box seen along u), m Sable's
 * mass. Integrated implicitly: over a step dt the relative speed is scaled by 1 / (1 + k |u| dt),
 * so drag never reverses the relative velocity however large the step or the speed.
 */
public final class Atmosphere {
    private Atmosphere() {}

    /** rho0 (Sable mass units per m^3), H (m), C (m). */
    public record Air(double seaLevelDensity, double scaleHeight, double ceiling) {
        public boolean any() {
            return seaLevelDensity > 0 && ceiling > 0;
        }

        public double density(double altitude) {
            if (!any() || altitude >= ceiling) return 0.0;
            double h = Math.max(0.0, altitude);
            double rho = seaLevelDensity * Math.exp(-h / scaleHeight);
            double from = 0.75 * ceiling;
            if (h > from) {
                double s = (h - from) / (ceiling - from);
                rho *= 1.0 - s * s * (3 - 2 * s);
            }
            return rho;
        }
    }

    private static final Air NONE = new Air(0, 1, 0);
    /** Titan's air (Dec 6): density at its datum (2.5 times the Overworld's default 0.02), scale height, ceiling. */
    public static final double TITAN_DENSITY = 0.05, TITAN_SCALE_HEIGHT = 110, TITAN_CEILING = 257;

    /** The air of a solar-system body by name (as SolarSystem names them). */
    public static Air of(String bodyName) {
        try {
            // the Nether (Dec 5): air like the Overworld's (user)
            if ("Overworld".equals(bodyName) || "Nether".equals(bodyName))
                return new Air(FlightConfig.OVERWORLD_AIR_DENSITY.get(), FlightConfig.OVERWORLD_SCALE_HEIGHT.get(), FlightConfig.OVERWORLD_AIR_CEILING.get());
            if ("Moon".equals(bodyName))
                return new Air(FlightConfig.MOON_AIR_DENSITY.get(), FlightConfig.MOON_SCALE_HEIGHT.get(), FlightConfig.MOON_AIR_CEILING.get());
            if ("Mars".equals(bodyName))
                return new Air(FlightConfig.MARS_AIR_DENSITY.get(), FlightConfig.MARS_SCALE_HEIGHT.get(), FlightConfig.MARS_AIR_CEILING.get());
        } catch (IllegalStateException e) {
            return NONE; // config not loaded (client side)
        }
        // Titan (Dec 6): thicker air than the Overworld's (real: 1.5 bar, 4.4 times as dense), deep and
        // hazy, up to the build limit like the Overworld's (fixed, no config)
        if ("Titan".equals(bodyName)) return new Air(TITAN_DENSITY, TITAN_SCALE_HEIGHT, TITAN_CEILING);
        // Jupiter (Dec 6): thick air over its cloud tops, for aerobraking (fixed, no config)
        if (GasGiant.is(bodyName)) return new Air(GasGiant.AIR_DENSITY, GasGiant.AIR_SCALE_HEIGHT, GasGiant.AIR_CEILING);
        return NONE;
    }

    /** The air of a planet dimension. */
    public static Air of(ResourceKey<Level> dimension) {
        Planet p = Planets.round(dimension);
        return p == null ? NONE : of(p.name());
    }

    public static double dragCoefficient() {
        try {
            return FlightConfig.DRAG_COEFFICIENT.get();
        } catch (IllegalStateException e) {
            return 1.0;
        }
    }

    /**
     * Frontal area (m^2) of a box of size lx, ly, lz (in the same axes as the unit direction u):
     * its projection on a plane across u.
     */
    public static double frontalArea(double lx, double ly, double lz, D3 u) {
        return Math.abs(u.x()) * ly * lz + Math.abs(u.y()) * lx * lz + Math.abs(u.z()) * lx * ly;
    }

    /**
     * Share of the air-relative velocity removed by drag over dt (implicit, in [0, 1)): the change
     * to add is -fraction * u.
     */
    public static double fraction(double density, double area, double mass, double speed, double dt) {
        if (density <= 0 || area <= 0 || !(mass > 0) || speed <= 0) return 0.0;
        double k = 0.5 * density * dragCoefficient() * area / mass;
        double x = k * speed * dt;
        return x / (1.0 + x);
    }

    /** Drag acceleration magnitude (m/s^2) at a relative speed, for reports and tests. */
    public static double acceleration(double density, double area, double mass, double speed) {
        if (density <= 0 || area <= 0 || !(mass > 0)) return 0.0;
        return 0.5 * density * dragCoefficient() * area / mass * speed * speed;
    }
}
