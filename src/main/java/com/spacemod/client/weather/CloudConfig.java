package com.spacemod.client.weather;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Client cloud settings (spacemod-clouds-client.toml): how the clouds are drawn here. Where the
 * clouds are, and their heights, come from the server's weather config so every player sees the
 * same clouds.
 */
public final class CloudConfig {
    private CloudConfig() {}

    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue ENABLED, FOG, ORBIT, MAP;
    public static final ModConfigSpec.ConfigValue<String> VISIBILITY;
    public static final ModConfigSpec.IntValue VOXEL, DISTANCE, ORBIT_RESOLUTION, FAR_DISTANCE, FAR_VOXEL;
    public static final ModConfigSpec.DoubleValue REBUILD_SECONDS, FOG_STRENGTH, ORBIT_REBUILD_SECONDS, OPACITY, BLOCK_FADE, NEAR_FADE;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.comment("Weather clouds on round planets (blocky 3D clouds shaped by the planet's weather).").push("clouds");
        ENABLED = b.comment("Draw the weather clouds (vanilla's clouds are off on planets with weather either way).").define("enabled", true);
        VOXEL = b.comment("Quality: width of a cloud block in blocks (smaller = finer and slower). Cloud blocks are 4 high.").defineInRange("voxelSize", 8, 2, 32);
        DISTANCE = b.comment("How far clouds are drawn (blocks from you).").defineInRange("distance", 384, 64, 2048);
        OPACITY = b.comment("How opaque cloud blocks are (1 = solid, 0.8 = vanilla-like).").defineInRange("opacity", 0.8, 0.1, 1.0);
        NEAR_FADE = b.comment("Cloud and fog blocks closer than this (blocks) turn see-through, gradually, clear within the last tenth of it (at most 4 blocks), for a smooth way into fog and cloud (0 = off). Short, so the fog round you thickens as the blocks fade.").defineInRange("nearFade", 40.0, 0.0, 128.0);
        BLOCK_FADE = b.comment("Where a cloud runs into blocks the blocks show: the cloud fades in over this many blocks in front of them (0 = a hard edge, the cloud drawn over them).").defineInRange("blockFade", 8.0, 0.0, 32.0);
        FAR_DISTANCE = b.comment("Blocky clouds further out, in bigger cloud blocks, to this distance (blocks; about the horizon at cloud height). 0 = none: the flat distant layer fills in beyond 'distance' instead.").defineInRange("farDistance", 1024, 0, 4096);
        FAR_VOXEL = b.comment("Width of the far cloud blocks (a quarter of that high, at least 4).").defineInRange("farVoxelSize", 16, 8, 128);
        REBUILD_SECONDS = b.comment("How often the clouds around you are rebuilt (seconds; they drift and change in between).").defineInRange("rebuildSeconds", 1.0, 0.25, 30.0);
        FOG = b.comment("Fog while you are inside a cloud.").define("fog", true);
        FOG_STRENGTH = b.comment("Multiplies how thick cloud and fog are to see through (1 = the preset as it is).").defineInRange("fogStrength", 1.0, 0.0, 3.0);
        VISIBILITY = b.comment("Visual range inside cloud and fog: mild (dense storm cloud 10 blocks, cloud 30, thick fog 48), standard (5, 15, 24) or harsh (3, 8, 12). Approximate ranges, scaled smoothly with density; thin fog sees further.")
                .defineInList("visibility", "standard", java.util.Arrays.asList("mild", "standard", "harsh")); // (List.of throws on a missing value while checking an older file)
        ORBIT = b.comment("The distant cloud layer: over the planet seen from high up and orbit (and beyond the 3D clouds lower down when farDistance is 0).").define("orbitLayer", true);
        ORBIT_RESOLUTION = b.comment("Its detail: texels per cube face edge.").defineInRange("orbitResolution", 128, 16, 512);
        ORBIT_REBUILD_SECONDS = b.comment("How often it is remade (seconds).").defineInRange("orbitRebuildSeconds", 3.0, 0.5, 60.0);
        MAP = b.comment("Clouds on the planet map (K on the map toggles this).").define("mapClouds", true);
        b.pop();
        SPEC = b.build();
    }
}
