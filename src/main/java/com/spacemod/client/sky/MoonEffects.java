package com.spacemod.client.sky;

import com.spacemod.SpaceMod;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent;

import javax.annotation.Nullable;

/**
 * The Moon's sky effects ("effects": "spacemod:moon" in its dimension type): a normal sky (so
 * LocalSkyRenderer draws it: black, stars, the Sun and the Overworld), no clouds, no sunrise
 * glow, no fog tint. Nov 28: with vanilla's End effects the End sky was drawn instead and the
 * Overworld never showed.
 */
public final class MoonEffects extends DimensionSpecialEffects {
    public MoonEffects() {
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

    @Nullable
    @Override
    public float[] getSunriseColor(float timeOfDay, float partialTicks) {
        return null;
    }

    public static void register(RegisterDimensionSpecialEffectsEvent e) {
        e.register(SpaceMod.id("moon"), new MoonEffects());
        // the space dimension too: its sky is drawn by LocalSkyRenderer from OrbitView (was the End sky)
        e.register(SpaceMod.id("space"), new MoonEffects());
        // Mars: the same (no vanilla clouds, no sunrise glow); its dusty sky and fog colours come from its biomes
        e.register(SpaceMod.id("mars"), new MoonEffects());
        // the Sun (Nov 30): the same; its glowing orange sky and fog come from its biomes
        e.register(SpaceMod.id("sun"), new MoonEffects());
        // the Nether (Dec 5): an Overworld-like sky with air (sunrise glow, fog by brightness) but no
        // vanilla clouds; its red fog comes from the nether biomes
        // fully qualified (Dec 6): inside this class (a DimensionSpecialEffects) a bare NetherEffects is
        // vanilla's inherited DimensionSpecialEffects.NetherEffects, a cave sky, so the round Nether
        // and Titan had no Sun, no stars and no fade to space
        e.register(SpaceMod.id("nether"), new com.spacemod.client.sky.NetherEffects());
        // Jupiter's moons (Dec 6): airless, like the Moon
        for (String m : new String[]{"io", "europa", "ganymede", "callisto"}) e.register(SpaceMod.id(m), new MoonEffects());
        // Saturn's moons (Dec 6): Enceladus airless; Titan a sky with air like the Nether's (no vanilla
        // clouds), its hazy orange colours from its biomes
        e.register(SpaceMod.id("enceladus"), new MoonEffects());
        e.register(SpaceMod.id("titan"), new com.spacemod.client.sky.NetherEffects());
        // Uranus's moons (Dec 6): airless
        for (String m : new String[]{"miranda", "ariel", "umbriel", "titania", "oberon"}) e.register(SpaceMod.id(m), new MoonEffects());
        e.register(SpaceMod.id("triton"), new MoonEffects()); // Neptune's Triton (Dec 6): airless
        e.register(SpaceMod.id("pluto"), new MoonEffects()); // Pluto and Charon (Dec 6): airless
        e.register(SpaceMod.id("charon"), new MoonEffects());
    }
}
