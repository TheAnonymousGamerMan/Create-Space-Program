package com.spacemod.client.globe;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Client settings for the distant planet (config/spacemod-globe-client.toml). */
public final class GlobeConfig {
    private GlobeConfig() {}

    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue ENABLED;
    public static final ModConfigSpec.IntValue MAX_RESOLUTION;
    public static final ModConfigSpec.IntValue MESH_DETAIL;
    public static final ModConfigSpec.IntValue TEXTURE_RESOLUTION;
    public static final ModConfigSpec.IntValue FADE_START_Y;
    public static final ModConfigSpec.IntValue FADE_END_Y;
    public static final ModConfigSpec.DoubleValue APPROXIMATE_DESATURATION;
    public static final ModConfigSpec.DoubleValue NIGHT_LIGHT;
    public static final ModConfigSpec.BooleanValue PUSH_FOG;
    public static final ModConfigSpec.BooleanValue LOCAL_SKY;
    public static final ModConfigSpec.BooleanValue WATER_UNDERLAY;
    public static final ModConfigSpec.BooleanValue ATMOSPHERE;
    public static final ModConfigSpec.BooleanValue REENTRY;
    public static final ModConfigSpec.BooleanValue DIAGNOSTIC_LOGS;
    public static final ModConfigSpec.BooleanValue CURVATURE;
    public static final ModConfigSpec.BooleanValue RELIEF;
    public static final ModConfigSpec.IntValue CURVE_START_Y;
    public static final ModConfigSpec.IntValue CURVE_END_Y;
    public static final ModConfigSpec.DoubleValue GROUND_CURVE;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.push("globe");
        ENABLED = b.comment("Draw the planet as a globe below you when high up.").define("enabled", true);
        MAX_RESOLUTION = b.comment(
                        "Texels per face side of the planet surface map (16, 32, 64, 128 or 256; rounded down to one of those).",
                        "Coarse levels arrive first and are replaced by finer ones. Each level is sampled once per world by the",
                        "server (background threads; 128: about 98k samples) and kept in the world's data/spacemod_globe folder.",
                        "Texture memory: 6 x res x res x 4 bytes (128: 384 KB, 256: 1.5 MB).")
                .defineInRange("maxResolution", 256, 16, 256);
        MESH_DETAIL = b.comment("Quads per face side of the sphere mesh (6 x n x n quads).").defineInRange("meshDetail", 64, 8, 256);
        RELIEF = b.comment("Give the globe the terrain's real heights (mountains and valleys from the server's survey, lit by the Sun)",
                        "instead of a smooth ball.").define("relief", true);
        TEXTURE_RESOLUTION = b.comment("Texels per face side of the globe's textures, painted from your explored map (a power of two).",
                        "0 = automatic: one texel per block, up to 2048 (1024 on the 4096 test world: 24 MB of video memory).",
                        "Unexplored parts use the server's survey (maxResolution), blended smoothly. 6 faces x n x n x 4 bytes,",
                        "plus a third for the smaller copies used from far away (mipmaps).")
                .defineInRange("textureResolution", 0, 0, 4096);
        FADE_START_Y = b.comment("The globe starts to fade in at this camera Y ...").defineInRange("fadeStartY", 130, -64, 2000);
        FADE_END_Y = b.comment("... and is fully opaque from this camera Y.").defineInRange("fadeEndY", 200, -64, 4000);
        APPROXIMATE_DESATURATION = b.comment(
                        "How much less saturated terrain taken from the world generator (not yet seen by you) is drawn than",
                        "terrain from your explored map (0 = same, 1 = grey). /spacemod globe mark tints it strongly instead.")
                .defineInRange("approximateDesaturation", 0.3, 0.0, 1.0);
        NIGHT_LIGHT = b.comment("Brightness of the night side (0 = black, 1 = no shading).").defineInRange("nightLight", 0.12, 0.0, 1.0);
        PUSH_FOG = b.comment("While the globe shows, push terrain fog out so the land below you isn't covered by fog colour.")
                .define("pushFog", true);
        CURVATURE = b.comment("Bend the real world into the planet's curve as you climb, so it meets the globe (visual only:",
                        "blocks, collisions and aiming stay flat).").define("curvature", true);
        CURVE_START_Y = b.comment("The bend starts at this camera Y (flat below, as vanilla) ...").defineInRange("curveStartY", 90, -64, 4000);
        CURVE_END_Y = b.comment("... and is the planet's true curve from this camera Y.").defineInRange("curveEndY", 150, -64, 8000);
        GROUND_CURVE = b.comment("How much of the planet's true curve shows on the ground, below curveStartY (0 = flat as vanilla,",
                        "1 = the true curve: on a small world the ground falls away and the horizon is near, as it really is).",
                        "Things around you hardly move (on the Overworld 0.02 blocks at 5 blocks away), so building and aiming are as usual.")
                .defineInRange("groundCurve", 1.0, 0.0, 1.0);
        WATER_UNDERLAY = b.comment(
                        "Under the land you have loaded (your render distance around you), draw the globe as plain water",
                        "instead of its map colours, fading out towards the edge, so the globe never shows through real water",
                        "(where the sea bed isn't drawn) as land or seams. Real land always draws over it.")
                .define("waterUnderlay", true);
        ATMOSPHERE = b.comment("Seen from high up or from space: a sunlit glow of air round the planet's edge (planets with air only).")
                .define("atmosphereGlow", true);
        REENTRY = b.comment("Re-entry effects: flames, smoke, an orange screen glow and fire sound when coming down fast through the air.",
                        "Off for now (deferred, Nov 29).")
                .define("reentryEffects", false);
        b.pop();
        b.push("sky");
        LOCAL_SKY = b.comment(
                        "On round planets, draw the sky for where you are: the sun, moon and stars at their true directions",
                        "for your latitude and longitude, and sky brightness, fog colour and the client's light level from the",
                        "local sun (one shared model with the globe's lighting). Off: vanilla's world-wide sky.",
                        "Server gameplay (mob spawning, beds, daylight sensors, crops, undead burning) still uses vanilla's",
                        "world-wide day time either way.")
                .define("localSky", true);
        b.pop();
        b.push("debug");
        DIAGNOSTIC_LOGS = b.comment("Write the repeating client diagnostics to the log (globe draw times every 30 s, slow frames",
                        "every 5 s while riding, map recorder notes, and the world map's frame-lock check every 3 s in flight).")
                .define("diagnosticLogs", false);
        b.pop();
        SPEC = b.build();
    }
}
