package com.spacemod.flight;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Server settings for orbital flight (config/spacemod-server.toml in the world's serverconfig). */
public final class FlightConfig {
    private FlightConfig() {}

    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.DoubleValue ENGINE_THRUST;
    public static final ModConfigSpec.DoubleValue SPACE_THRUST_SCALE;
    public static final ModConfigSpec.DoubleValue TURN_RATE;
    public static final ModConfigSpec.DoubleValue TURN_ACCELERATION;
    public static final ModConfigSpec.DoubleValue COMPUTER_TORQUE, WHEEL_TORQUE;
    public static final ModConfigSpec.BooleanValue FUEL_REQUIRED, VACUUM_NEEDS_SUIT;
    public static final ModConfigSpec.DoubleValue VACUUM_DAMAGE;
    public static final ModConfigSpec.DoubleValue FUEL_IMPULSE;
    public static final ModConfigSpec.IntValue SPACE_VIEW_DISTANCE;
    public static final ModConfigSpec.DoubleValue OVERWORLD_AIR_DENSITY, OVERWORLD_SCALE_HEIGHT, OVERWORLD_AIR_CEILING;
    public static final ModConfigSpec.DoubleValue MOON_AIR_DENSITY, MOON_SCALE_HEIGHT, MOON_AIR_CEILING;
    public static final ModConfigSpec.DoubleValue MARS_AIR_DENSITY, MARS_SCALE_HEIGHT, MARS_AIR_CEILING;
    public static final ModConfigSpec.DoubleValue DRAG_COEFFICIENT;
    public static final ModConfigSpec.DoubleValue SPACE_VIEW_Y;
    public static final ModConfigSpec.BooleanValue SPACE_SUPPRESS_PLAYER_TICKETS;
    public static final ModConfigSpec.BooleanValue DIAGNOSTICS;
    public static final ModConfigSpec.BooleanValue AUTO_PREGEN;
    public static final ModConfigSpec.IntValue PREGEN_PARALLEL;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.push("flight");
        ENGINE_THRUST = b.comment("Thrust unit at full throttle, in Sable force units (an iron Thruster gives 1.5 of these)",
                        "(Sable mass units x m/s^2; most blocks weigh 1 mass unit, and surface gravity is 11 m/s^2,",
                        "so one iron Thruster lifts about 1.5 x engineThrust / 11 blocks)")
                .defineInRange("engineThrust", 1500.0, 0.0, 1.0e7);
        SPACE_THRUST_SCALE = b.comment("Engine thrust above the atmosphere, as a fraction of engineThrust (fades in over the top",
                        "100 m of the atmosphere, so launches keep full power). Orbits here are small and slow (about 70 m/s),",
                        "so full surface thrust changes an orbit far too fast for planned burns.")
                .defineInRange("spaceThrustScale", 0.1, 0.001, 1.0);
        TURN_RATE = b.comment("Turn rate a Flight Computer steers to at full input (rad/s)")
                .defineInRange("turnRate", 0.8, 0.0, 10.0);
        TURN_ACCELERATION = b.comment("The most a ship's turn rate can change, however many Reaction Wheels it has (rad/s^2)")
                .defineInRange("turnAcceleration", 1.5, 0.0, 100.0);
        COMPUTER_TORQUE = b.comment("Turning torque of a Flight Computer's own small wheels (Sable mass x m^2 / s^2; a ship's",
                        "angular acceleration is torque / its moment of inertia; the 3 x 3 test rocket's is about 45)")
                .defineInRange("computerTorque", 35.0, 0.0, 1.0e7);
        WHEEL_TORQUE = b.comment("Turning torque each Reaction Wheel on a ship adds")
                .defineInRange("wheelTorque", 40.0, 0.0, 1.0e7);
        FUEL_REQUIRED = b.comment("Thrusters burn Rocket Fuel from Create Fluid Tanks on the ship (false: they need none)")
                .define("fuelRequired", true);
        FUEL_IMPULSE = b.comment("Impulse from 1 mB of Rocket Fuel in an iron Thruster (Sable force units x seconds; better bases",
                        "get more, divided by their tier's fuel use). The test rocket (mass about 41) gets about 220 m/s of",
                        "delta-v from one full Create Fluid Tank (8000 mB)")
                .defineInRange("fuelImpulse", 1.125, 0.001, 1.0e6);
        VACUUM_NEEDS_SUIT = b.comment("Players without a Space Suit take damage where there is no air: space, airless worlds, high up (Dec 11)")
                .define("vacuumNeedsSuit", true);
        VACUUM_DAMAGE = b.comment("Damage a second in vacuum without a Space Suit (2 = one heart)")
                .defineInRange("vacuumDamage", 2.0, 0.0, 1000.0);
        SPACE_VIEW_Y = b.comment("Above this world Y on a round planet, players only get spaceViewDistance chunks",
                        "(so the server doesn't generate terrain under a ship at orbital speed)")
                .defineInRange("spaceViewY", 400.0, -64.0, 1.0e6);
        SPACE_VIEW_DISTANCE = b.defineInRange("spaceViewDistance", 3, 2, 32);
        SPACE_SUPPRESS_PLAYER_TICKETS = b.comment("Above spaceViewY, also leave the player out of vanilla's chunk-loading tickets",
                        "(those load the server's whole view distance around a player regardless of what is sent to them).",
                        "The chunks the player sees still load through the planet view's own tickets.")
                .define("spaceSuppressPlayerTickets", true);
        DIAGNOSTICS = b.comment("Write the repeating server diagnostics to the log: flight calibration (mass, thrust, acceleration)",
                        "every second while engines fire, continuity probes and attitude traces, slow-tick reports every 5 s,",
                        "big chunk-view rebuilds and pilot tickets. Off by default; turn on when chasing a problem.")
                .define("diagnostics", false);
        b.pop();
        b.push("atmosphere");
        b.comment("Air drag on spacecraft (ships with a Flight Computer): F = 0.5 * density * Cd * area * speed^2, against the",
                "velocity relative to the air (which turns with the planet). Density = seaLevelDensity * exp(-altitude / scaleHeight),",
                "tapering smoothly to nothing over the top quarter below the ceiling. Altitude is above the planet's sea-level",
                "sphere, the same on every face and in space. Density is in Sable's mass units per cubic metre (a small",
                "rocket is about 40), not kg. The ceiling is also where the atmosphere ends for rails, the sky and EVA.");
        OVERWORLD_AIR_DENSITY = b.comment("Overworld: air density at sea level (0 = no air drag).").defineInRange("overworldSeaLevelDensity", 0.02, 0.0, 100.0);
        OVERWORLD_SCALE_HEIGHT = b.comment("Overworld: height (m) over which the air thins by a factor e.").defineInRange("overworldScaleHeight", 80.0, 1.0, 100000.0);
        OVERWORLD_AIR_CEILING = b.comment("Overworld: top of the atmosphere (m above sea level).").defineInRange("overworldCeiling", 257.0, 1.0, 100000.0);
        MOON_AIR_DENSITY = b.comment("Moon: air density at its datum (0: airless).").defineInRange("moonSeaLevelDensity", 0.0, 0.0, 100.0);
        MOON_SCALE_HEIGHT = b.defineInRange("moonScaleHeight", 50.0, 1.0, 100000.0);
        MOON_AIR_CEILING = b.comment("Moon: top of its atmosphere, if it has one (with density 0 the Moon keeps its airless rules).")
                .defineInRange("moonCeiling", 100.0, 1.0, 100000.0);
        MARS_AIR_DENSITY = b.comment("Mars: air density at its datum (thin: a fifth of the Overworld's).").defineInRange("marsSeaLevelDensity", 0.004, 0.0, 100.0);
        MARS_SCALE_HEIGHT = b.defineInRange("marsScaleHeight", 30.0, 1.0, 100000.0);
        MARS_AIR_CEILING = b.comment("Mars: top of its atmosphere (m above its datum). Low: Mars is only the Moon's size (Nov 30).").defineInRange("marsCeiling", 110.0, 1.0, 100000.0);
        DRAG_COEFFICIENT = b.comment("Drag coefficient Cd of a ship (about 1 for a blunt box; the area is its bounding box seen along the wind).")
                .defineInRange("dragCoefficient", 1.0, 0.0, 10.0);
        b.pop();
        b.push("pregen");
        AUTO_PREGEN = b.comment("Generate every planet's whole surface in the background, starting when a world is created",
                        "(and resuming after restarts until done), with a progress bar for everyone. Terrain generated",
                        "while flying over it at orbital speed otherwise costs server time (stutter). /csp pregen stop",
                        "stops it for this world; /csp pregen start resumes it.")
                .define("autoPregen", true);
        PREGEN_PARALLEL = b.comment("Chunks generated at once by the automatic pregeneration (more = faster, more CPU)")
                .defineInRange("pregenParallel", 24, 1, 256);
        b.pop();
        SPEC = b.build();
    }
}
