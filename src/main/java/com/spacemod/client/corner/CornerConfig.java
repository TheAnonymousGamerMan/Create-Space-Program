package com.spacemod.client.corner;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Client settings for input and drawing cube corners (config/spacemod-client.toml). */
public final class CornerConfig {
    private CornerConfig() {}

    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue SEAMLESS;
    public static final ModConfigSpec.BooleanValue BATCH_MOUSE;
    public static final ModConfigSpec.DoubleValue PROTECTED_ANGLE;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.push("corners");
        SEAMLESS = b.comment(
                        "Draw the three faces at a cube corner as one continuous fan (no duplicated quadrant, no cut).",
                        "The land behind the corner is stretched sideways to close the 90 degree gap.",
                        "Off: the older view with a duplicated quadrant split along a divider.")
                .define("seamless", true);
        PROTECTED_ANGLE = b.comment(
                        "Half-angle (degrees, around the corner) of the undistorted sector centred on you.",
                        "Larger keeps more of the land around you exact but stretches the land behind the corner more",
                        "(30: up to 1.9x sideways, 50: 2.1x, 75: 2.5x).")
                .defineInRange("protectedAngle", 50.0, 20.0, 100.0);
        b.pop();
        BATCH_MOUSE = b.comment("Batch high-rate mouse movement during gameplay on Windows x64. Requires Raw Mouse Input.")
                .define("batchMouse", Boolean.getBoolean("spacemod.batchMouseDefault"));
        SPEC = b.build();
    }
}
