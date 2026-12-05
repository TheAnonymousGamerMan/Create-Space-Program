package com.spacemod.weather;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Server settings for the planet weather (serverconfig/spacemod-weather-server.toml). */
public final class WeatherConfig {
    private WeatherConfig() {}

    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.DoubleValue PRESSURIZER_STRESS, PRESSURIZER_LOW, PRESSURIZER_HIGH, PRESSURIZER_CAP, PRESSURIZER_JOIN, PRESSURIZER_RADIUS, FORECAST_EVERY, RADAR_STRESS, CLOUD_BASE, CLOUD_TOP, STORM_TOP, CLOUD_BASE_PER_DEGREE, FOG_FREQUENCY, FOG_DENSITY, FOG_THICKNESS;
    public static final ModConfigSpec.BooleanValue ENABLED;
    public static final ModConfigSpec.IntValue GRID, STEP_TICKS, SYSTEMS_MIN, SYSTEMS_MAX, LIGHTNING_RARITY;
    public static final ModConfigSpec.DoubleValue CROSSING_DAYS, ELEVATION_SCALE, FORCED_RADIUS, FORCED_MINUTES, RAIN_THRESHOLD;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.comment("Planet weather: a coarse grid over each planet with air, simulated on the server whether or not",
                "chunks are loaded, saved with the world. Time: 1 weather hour = 1,000 ticks = 50 real seconds (an in-game",
                "day is 24 weather hours).").push("weather");
        ENABLED = b.comment("Local weather on round planets with air (off: vanilla's world-wide weather).").define("enabled", true);
        GRID = b.comment("Cells per cube face side (6 x n x n cells). Changing it starts the weather afresh.").defineInRange("gridPerFace", 32, 8, 64);
        STEP_TICKS = b.comment("Game ticks between simulation steps (100 = 5 real seconds = 0.1 weather hour).").defineInRange("stepTicks", 100, 20, 1200);
        CROSSING_DAYS = b.comment("In-game days for the steering winds to carry a weather system across one cube face.").defineInRange("faceCrossingDays", 1.0, 0.1, 20.0);
        ELEVATION_SCALE = b.comment("How much colder high ground is than its height alone gives (6.5 C per 1,000 m times this; small planets",
                "have low mountains).").defineInRange("elevationScale", 25.0, 0.0, 200.0);
        SYSTEMS_MIN = b.comment("Weather systems (highs and lows) kept going at least ...").defineInRange("systemsMin", 4, 0, 40);
        SYSTEMS_MAX = b.comment("... and at most.").defineInRange("systemsMax", 7, 0, 40);
        FORCED_RADIUS = b.comment("Default radius (blocks) of weather forced by /spacemod weather here.").defineInRange("forcedRadius", 96.0, 8.0, 100000.0);
        FORCED_MINUTES = b.comment("Default duration (real minutes) of forced weather.").defineInRange("forcedMinutes", 10.0, 0.1, 1440.0);
        RAIN_THRESHOLD = b.comment("Rain intensity (0..1) from which it counts as raining at a place (wet entities, fire, snow cover).").defineInRange("rainThreshold", 0.15, 0.0, 1.0);
        LIGHTNING_RARITY = b.comment("In a storm, the chance per chunk per tick of a lightning strike is 1 in this (vanilla: 100000).").defineInRange("lightningRarity", 6000, 10, 10000000);
        b.pop();
        b.comment("Clouds (the same for every player: drawn by each game from the weather, heights from here).").push("clouds");
        CLOUD_BASE = b.comment("Cloud base (Y).").defineInRange("cloudBase", 192.0, -64.0, 1000.0);
        CLOUD_TOP = b.comment("Top of a full cloud deck (Y).").defineInRange("cloudTop", 260.0, -64.0, 1000.0);
        STORM_TOP = b.comment("How high storm towers reach (Y).").defineInRange("stormTop", 300.0, -64.0, 1000.0);
        CLOUD_BASE_PER_DEGREE = b.comment("Cloud base height above the ground per degree C of temperature/dewpoint spread (blocks). Humid air (small spread) gives low cloud; cloudBase is the highest a base sits.").defineInRange("cloudBasePerDegree", 5.0, 0.5, 50.0);
        b.pop();
        b.comment("Fog: radiation fog (clear calm humid nights, hollows), advection fog (humid air over a colder surface, coasts) and frontal fog (steady rain into saturated air).").push("fog");
        FOG_FREQUENCY = b.comment("How readily fog forms (1 = normal, 0 = never).").defineInRange("frequency", 1.0, 0.0, 5.0);
        FOG_DENSITY = b.comment("How thick fog can get (0..1).").defineInRange("density", 1.0, 0.0, 1.0);
        FOG_THICKNESS = b.comment("How deep fog layers are (1 = normal: radiation 6-28 blocks, advection 14-50, frontal 24-70).").defineInRange("thickness", 1.0, 0.1, 4.0);
        b.pop();
        b.comment("Low and High Pressurizers: Create machines that make a low or a high where they stand, deeper the faster they turn.").push("pressurizers");
        PRESSURIZER_STRESS = b.comment("Stress impact per RPM of each pressurizer.").defineInRange("stress", 8.0, 0.0, 1024.0);
        PRESSURIZER_LOW = b.comment("How deep a Low Pressurizer's low is at 256 RPM (hPa; about a fifth of that at 16 RPM).").defineInRange("lowHpa", 25.0, 0.0, 60.0);
        PRESSURIZER_HIGH = b.comment("How strong a High Pressurizer's high is at 256 RPM (hPa).").defineInRange("highHpa", 20.0, 0.0, 60.0);
        PRESSURIZER_CAP = b.comment("The strongest a pressurizer system can be, however many pressurizers (hPa).").defineInRange("capHpa", 30.0, 0.0, 60.0);
        PRESSURIZER_JOIN = b.comment("Pressurizers within this many blocks of one another make one system (lows add up, a low and a high cancel).").defineInRange("joinBlocks", 120.0, 1.0, 10000.0);
        PRESSURIZER_RADIUS = b.comment("How wide a pressurizer system is (blocks from its centre).").defineInRange("radiusBlocks", 130.0, 10.0, 10000.0);
        b.pop();
        b.comment("Forecasts: the weather run ahead 24 weather hours on a separate copy (its own random numbers; the live weather is never touched).").push("forecast");
        FORECAST_EVERY = b.comment("Weather hours between forecasts (1 = every 50 real seconds; each takes a few seconds on a background thread).").defineInRange("everyHours", 1.0, 0.5, 24.0);
        b.pop();
        b.push("radar");
        RADAR_STRESS = b.comment("Weather Radar: stress impact per RPM (Create stress units).").defineInRange("radarStress", 4.0, 0.0, 1024.0);
        b.pop();
        SPEC = b.build();
    }
}
