package com.spacemod.client.sky;

import net.minecraft.world.phys.Vec3;

/**
 * The Nether's sky effects (Dec 5, "effects": "spacemod:nether" in its dimension type): an
 * Overworld-like sky with air, so LocalSkyRenderer draws it (blue by day, the round Sun, sunrise
 * glow, stars at night), but no vanilla clouds (no water weather there). Fog darkens with the
 * light like the Overworld's; its red colour comes from the nether biomes. Vanilla's own Nether
 * effects drew no sky at all (a cave world).
 */
public final class NetherEffects extends net.minecraft.client.renderer.DimensionSpecialEffects {
    public NetherEffects() {
        super(Float.NaN, true, SkyType.NORMAL, false, false);
    }

    @Override
    public Vec3 getBrightnessDependentFogColor(Vec3 fog, float brightness) {
        return fog.multiply(brightness * 0.94F + 0.06F, brightness * 0.94F + 0.06F, brightness * 0.91F + 0.09F);
    }

    @Override
    public boolean isFoggyAt(int x, int y) {
        return false;
    }
}
