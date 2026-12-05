package com.spacemod.planet;

import com.spacemod.SpaceMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import javax.annotation.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/** All planets in the mod. */
public final class Planets {
    private Planets() {}

    /**
     * Overworld. Its size is chosen per world (World Type on the Create World screen, see
     * {@link PlanetSizes}); 16,384 blocks (radius ~2,608) is the "Default" world type, from
     * data/minecraft/worldgen/noise_settings/overworld.json. This constant is only the fallback
     * before a world has said its size.
     */
    public static final Planet OVERWORLD = new Planet("Overworld", Level.OVERWORLD, 1.0, 16384);

    /**
     * Moon: a round world half the Overworld's circumference (its terrain settings say -2, see
     * PlanetDensityFunctions.resolve), 1/6 g (Sable gravity 1.8 m/s^2, dimension_physics/moon.json).
     * The fallback size here is half the default Overworld's.
     */
    public static final Planet MOON = new Planet("Moon",
            ResourceKey.create(Registries.DIMENSION, SpaceMod.id("moon")), 0.165, 8192);

    /**
     * Mars (Nov 30): round, half the Overworld's circumference like the Moon (terrain settings say
     * -2), 0.38 g (Sable gravity 4.2 m/s^2, dimension_physics/mars.json), thin air, no water.
     */
    public static final Planet MARS = new Planet("Mars",
            ResourceKey.create(Registries.DIMENSION, SpaceMod.id("mars")), 0.38, 8192);

    /**
     * The Sun's surface (Nov 30): round, twice the Overworld's circumference (terrain settings say
     * 2), a lava ocean with a crust floating on it, nether rules (ultrawarm: water can't be placed).
     * Gravity twice the Overworld's, the same for orbits in space (SolarSystem.SUN_GM_RATIO) as in
     * its own dimension (Sable gravity 22 m/s^2, dimension_physics/sun.json) since Dec 5, so the
     * hand-off needs no speed scaling (HandOff.speedScale is 1).
     * Always day. No air, no heat damage (user, Nov 30).
     */
    public static final Planet SUN = new Planet("Sun",
            ResourceKey.create(Registries.DIMENSION, SpaceMod.id("sun")), 2.0, 32768);

    /**
     * The Nether (Dec 5): minecraft:the_nether made a round planet in Venus's place, with an open
     * surface (no bedrock roof), the Overworld's size (terrain settings say 1) and gravity,
     * Overworld-like air, nether biomes and lava seas, nether rules (ultrawarm). Nether portals
     * are off (NetherRules): ships are the way there. Worlds made before this keep their old flat
     * Nether, which stays out of the solar system (not round, so no landing).
     */
    public static final Planet NETHER = new Planet("Nether", Level.NETHER, 1.0, 16384);

    /** Overworld first: the others' sizes are fractions or multiples of its size (PlanetSizes.configure). */
    public static final List<Planet> ALL = List.of(OVERWORLD, MOON, MARS, SUN, NETHER);

    /** The Nether's dimension (round in worlds made since Dec 5). */
    public static boolean isNether(@Nullable ResourceKey<Level> dimension) {
        return Level.NETHER.equals(dimension);
    }

    /** The Sun's surface dimension. */
    public static boolean isSun(@Nullable ResourceKey<Level> dimension) {
        return SUN.dimension().equals(dimension);
    }

    /** Planet dimension of a solar-system body by its name (the Sun's surface too; null for unknown names). */
    @Nullable
    public static ResourceKey<Level> dimensionNamed(String bodyName) {
        for (Planet p : ALL) if (p.name().equalsIgnoreCase(bodyName)) return p.dimension();
        return null;
    }

    /** Worlds without seas: no water underlay on the globe, no ocean colours (the Moon, Mars). */
    public static boolean dry(ResourceKey<Level> dimension) {
        return dimension.equals(MOON.dimension()) || dimension.equals(MARS.dimension()) || dimension.equals(SUN.dimension())
                || dimension.equals(NETHER.dimension()); // the Nether's seas are lava
    }

    /**
     * Whether a planet dimension has air, without the server config (clients: sky, reentry glow).
     * The drag model's numbers are Atmosphere's (FlightConfig).
     */
    public static boolean hasAir(ResourceKey<Level> dimension) {
        return dimension.equals(OVERWORLD.dimension()) || dimension.equals(MARS.dimension()) || dimension.equals(NETHER.dimension());
    }

    /** Whether the weather simulation (water clouds, rain, storms) runs on a planet: the Overworld only. */
    public static boolean hasWeather(ResourceKey<Level> dimension) {
        return dimension.equals(OVERWORLD.dimension());
    }

    private static final Map<ResourceKey<Level>, Planet> BY_DIMENSION =
            ALL.stream().collect(Collectors.toMap(Planet::dimension, Function.identity()));

    /** Sizes of the current world (set on server start and sent to clients); overrides the defaults. */
    private static final Map<ResourceKey<Level>, Planet> ACTIVE = new ConcurrentHashMap<>();

    @Nullable
    public static Planet get(ResourceKey<Level> dimension) {
        Planet p = ACTIVE.get(dimension);
        return p != null ? p : BY_DIMENSION.get(dimension);
    }

    /** The planet in this dimension, only if it is round. */
    @Nullable
    public static Planet round(ResourceKey<Level> dimension) {
        Planet p = get(dimension);
        return p != null && p.isRound() ? p : null;
    }

    /** This world's circumference for a planet dimension (0 = flat, e.g. a Superflat world). */
    public static void setCircumference(ResourceKey<Level> dimension, int circumference) {
        Planet base = BY_DIMENSION.get(dimension);
        if (base == null) return;
        ACTIVE.put(dimension, new Planet(base.name(), dimension, base.gravity(), circumference));
        // the Moon's orbit (and so the sky) scales with the Overworld; a flat world keeps the default system
        if (base == OVERWORLD && circumference > 0) {
            com.spacemod.orbit.Celestial.useSystem(com.spacemod.orbit.SolarSystem.of(circumference));
        }
    }

    /** Current circumference of every planet, by dimension id (what clients are sent). */
    public static Map<net.minecraft.resources.ResourceLocation, Integer> sizes() {
        Map<net.minecraft.resources.ResourceLocation, Integer> out = new HashMap<>();
        for (Planet p : ALL) out.put(p.dimension().location(), get(p.dimension()).circumference());
        return out;
    }
}
