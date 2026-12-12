package com.spacemod.planet;

import com.spacemod.SpaceMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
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

    /** Initial choice only. Existing worlds keep their original generator settings. */
    public static final ResourceKey<WorldPreset> NEW_WORLD_PRESET =
            ResourceKey.create(Registries.WORLD_PRESET, SpaceMod.id("planet_4096"));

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
    /**
     * Jupiter's moons (Dec 6): small airless worlds, each half the Overworld's circumference (like
     * our Moon) with its real gravity (JovianTerrain draws them; SolarSystem.JovianMoon places them).
     */
    public static final Planet IO = new Planet("Io", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("io")), 1.80 / 11.0, 8192);
    public static final Planet EUROPA = new Planet("Europa", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("europa")), 1.31 / 11.0, 8192);
    public static final Planet GANYMEDE = new Planet("Ganymede", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("ganymede")), 1.43 / 11.0, 8192);
    public static final Planet CALLISTO = new Planet("Callisto", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("callisto")), 1.24 / 11.0, 8192);
    public static final List<Planet> JOVIAN = List.of(IO, EUROPA, GANYMEDE, CALLISTO);

    /**
     * Saturn's moons (Dec 6, SaturnTerrain draws them; SolarSystem.KronianMoon places them):
     * Titan half the Overworld's circumference, 0.14 g, thick hazy orange air (denser than the
     * Overworld's), dunes, highlands and dark polar lakes; Enceladus a quarter of the Overworld's
     * circumference, very light (0.6 m/s^2), airless, bright ice with blue "tiger stripe" rifts and
     * geysers near its south pole.
     */
    public static final Planet TITAN = new Planet("Titan", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("titan")), 1.51 / 11.0, 8192);
    public static final Planet ENCELADUS = new Planet("Enceladus", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("enceladus")), 0.6 / 11.0, 4096);
    public static final List<Planet> KRONIAN = List.of(TITAN, ENCELADUS);

    /**
     * Uranus's five big moons (Dec 6, UranusTerrain draws them; SolarSystem.UranianMoon places
     * them): airless; Miranda, Ariel and Umbriel a quarter of the Overworld's circumference,
     * Titania and Oberon half; gravities as SolarSystem.UranianMoon (raised from the real ones,
     * 0.08-0.38 m/s^2, so walking works).
     */
    public static final Planet MIRANDA = new Planet("Miranda", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("miranda")), 0.5 / 11.0, 4096);
    public static final Planet ARIEL = new Planet("Ariel", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("ariel")), 0.8 / 11.0, 4096);
    public static final Planet UMBRIEL = new Planet("Umbriel", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("umbriel")), 0.7 / 11.0, 4096);
    public static final Planet TITANIA = new Planet("Titania", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("titania")), 0.9 / 11.0, 8192);
    public static final Planet OBERON = new Planet("Oberon", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("oberon")), 0.85 / 11.0, 8192);
    public static final List<Planet> URANIAN = List.of(MIRANDA, ARIEL, UMBRIEL, TITANIA, OBERON);

    /**
     * Neptune's moon Triton (Dec 6, TritonTerrain draws it; SolarSystem places it, backwards round
     * Neptune): half the Overworld's circumference, its real 0.78 m/s^2, airless, a pink polar cap
     * with geysers, cantaloupe terrain and young plains.
     */
    public static final Planet TRITON = new Planet("Triton", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("triton")), 0.78 / 11.0, 8192);

    /**
     * Pluto and Charon (Dec 6, PlutoTerrain draws them; SolarSystem places them): airless; Pluto a
     * quarter of the Overworld's circumference with its real 0.62 m/s^2, Sputnik Planitia, ice
     * mountains and dark Cthulhu; Charon an eighth, 0.45 m/s^2, a red north pole and a canyon belt.
     */
    public static final Planet PLUTO = new Planet("Pluto", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("pluto")), 0.62 / 11.0, 4096);
    public static final Planet CHARON = new Planet("Charon", ResourceKey.create(Registries.DIMENSION, SpaceMod.id("charon")), 0.45 / 11.0, 2048);

    public static final List<Planet> ALL = List.of(OVERWORLD, MOON, MARS, SUN, NETHER, IO, EUROPA, GANYMEDE, CALLISTO, TITAN, ENCELADUS,
            MIRANDA, ARIEL, UMBRIEL, TITANIA, OBERON, TRITON, PLUTO, CHARON);

    /** Pluto's or Charon's dimension. */
    public static boolean isPlutonian(@Nullable ResourceKey<Level> dimension) {
        return PLUTO.dimension().equals(dimension) || CHARON.dimension().equals(dimension);
    }

    public static boolean isTriton(@Nullable ResourceKey<Level> dimension) {
        return TRITON.dimension().equals(dimension);
    }

    /** One of Uranus's moons' dimensions. */
    public static boolean isUranian(@Nullable ResourceKey<Level> dimension) {
        for (Planet p : URANIAN) if (p.dimension().equals(dimension)) return true;
        return false;
    }

    /** One of Saturn's moons' dimensions. */
    public static boolean isKronian(@Nullable ResourceKey<Level> dimension) {
        for (Planet p : KRONIAN) if (p.dimension().equals(dimension)) return true;
        return false;
    }

    public static boolean isTitan(@Nullable ResourceKey<Level> dimension) {
        return TITAN.dimension().equals(dimension);
    }

    /** One of Jupiter's moons' dimensions. */
    public static boolean isJovian(@Nullable ResourceKey<Level> dimension) {
        for (Planet p : JOVIAN) if (p.dimension().equals(dimension)) return true;
        return false;
    }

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
                || dimension.equals(NETHER.dimension()) // the Nether's seas are lava
                || isJovian(dimension) || dimension.equals(ENCELADUS.dimension()) // Titan has lakes
                || isUranian(dimension) || isTriton(dimension) || isPlutonian(dimension);
    }

    /**
     * Whether a planet dimension has air, without the server config (clients: sky, reentry glow).
     * The drag model's numbers are Atmosphere's (FlightConfig).
     */
    public static boolean hasAir(ResourceKey<Level> dimension) {
        return dimension.equals(OVERWORLD.dimension()) || dimension.equals(MARS.dimension()) || dimension.equals(NETHER.dimension())
                || isTitan(dimension);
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
