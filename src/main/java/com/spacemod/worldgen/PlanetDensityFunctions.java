package com.spacemod.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacemod.SpaceMod;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.Mth;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;

import java.util.Set;

/**
 * Density functions that turn a normal noise-based dimension into a globe.
 *
 * Usage (see data/minecraft/worldgen/noise_settings/overworld.json): every entry of the
 * noise router is wrapped in
 *   {"type": "spacemod:planet", "circumference": 16384, "role": "...", "argument": <original>}
 *
 * When the game wires up the router, {@link Root} rewrites the tree under it:
 *  1. Sphere: every noise sampler is re-pointed at the block centre's real position on the
 *     planet: {@link SphereNoise} for noise / shifted_noise / shift_a / shift_b, and
 *     {@link SphereSampled} for old_blended_noise (surface detail), weird_scaled_sampler
 *     (spaghetti caves) and any other leaf. So terrain, caves, ores and biomes are continuous
 *     over the whole cube sphere: every edge and corner, both poles, the east-west seam.
 *     Sampling at block centres matters: edge crossings map block centres onto block centres
 *     exactly, while block corners would land up to a block off across turned edges.
 *     Re-pointing at the leaves (instead of around the whole tree) keeps vanilla's per-chunk
 *     caches and interpolation working at full speed.
 *     ({@link Leaf}, the old east-west cross-fade, is no longer used; its type stays registered.)
 *  2. Climate: with role "temperature" the result is blended toward freezing at high latitude
 *     ({@link Polar}), so the poles are icy.
 */
public final class PlanetDensityFunctions {
    private PlanetDensityFunctions() {}

    public static final DeferredRegister<MapCodec<? extends DensityFunction>> TYPES =
            DeferredRegister.create(Registries.DENSITY_FUNCTION_TYPE, SpaceMod.MODID);

    static {
        TYPES.register("planet", () -> Root.MAP_CODEC);
        TYPES.register("planet_leaf", () -> Leaf.MAP_CODEC);
        TYPES.register("planet_polar", () -> Polar.MAP_CODEC);
        TYPES.register("planet_sphere", () -> SphereNoise.MAP_CODEC);
        TYPES.register("planet_sphere_point", () -> SphereSampled.Point.MAP_CODEC);
        TYPES.register("planet_sphere_weird", () -> SphereSampled.Weird.MAP_CODEC);
        TYPES.register("moon_height", () -> MoonTerrain.MAP_CODEC);
        TYPES.register("moon_mare", () -> MoonTerrain.Mare.MAP_CODEC);
        TYPES.register("mars_height", () -> MarsTerrain.MAP_CODEC);
        TYPES.register("mars_climate", () -> MarsTerrain.Climate.MAP_CODEC);
        TYPES.register("nether_height", () -> NetherTerrain.MAP_CODEC);
        TYPES.register("nether_climate", () -> NetherTerrain.Climate.MAP_CODEC);
        TYPES.register("nether_humidity", () -> NetherTerrain.Humidity.MAP_CODEC);
        // Jupiter's moons (Dec 6): io_height, io_climate, europa_height, ...
        for (JovianTerrain.Style st : JovianTerrain.Style.values()) {
            String n = st.name().toLowerCase(java.util.Locale.ROOT);
            TYPES.register(n + "_height", () -> st.height.mapCodec);
            TYPES.register(n + "_climate", () -> st.climate.mapCodec);
        }
        // Saturn's moons (Dec 6): titan_height, titan_climate, enceladus_height, enceladus_climate
        for (SaturnTerrain.Style st : SaturnTerrain.Style.values()) {
            String n = st.name().toLowerCase(java.util.Locale.ROOT);
            TYPES.register(n + "_height", () -> st.height.mapCodec);
            TYPES.register(n + "_climate", () -> st.climate.mapCodec);
        }
        // Uranus's moons (Dec 6): miranda_height, miranda_climate, ariel_..., umbriel_..., titania_..., oberon_...
        for (UranusTerrain.Style st : UranusTerrain.Style.values()) {
            TYPES.register(st.id() + "_height", () -> st.height.mapCodec);
            TYPES.register(st.id() + "_climate", () -> st.climate.mapCodec);
        }
        // Triton (Dec 6)
        TYPES.register("triton_height", () -> TritonTerrain.HEIGHT.mapCodec);
        TYPES.register("triton_climate", () -> TritonTerrain.CLIMATE.mapCodec);
        // Pluto and Charon (Dec 6)
        for (PlutoTerrain.Style st : PlutoTerrain.Style.values()) {
            TYPES.register(st.id() + "_height", () -> st.height.mapCodec);
            TYPES.register(st.id() + "_climate", () -> st.climate.mapCodec);
        }
        TYPES.register("sun_height", () -> SunTerrain.MAP_CODEC);
        TYPES.register("sun_climate", () -> SunTerrain.Climate.MAP_CODEC);
    }

    public static void register(IEventBus modBus) {
        TYPES.register(modBus);
    }

    // ------------------------------------------------------------------ shared math

    /**
     * A circumference in blocks (256 and up), or a negative n for "the Overworld's divided by -n"
     * (the Moon's settings say -2: its size follows the world's Overworld size, chosen per world).
     */
    private static final Codec<Integer> CIRCUMFERENCE = Codec.INT.validate(c -> c >= 256 && c <= (1 << 24) || c <= -1 && c >= -64 || c >= 1 && c <= 16
            ? com.mojang.serialization.DataResult.success(c)
            : com.mojang.serialization.DataResult.error(() -> "circumference must be 256.." + (1 << 24) + ", -1..-64 (a fraction of the Overworld's) or 1..16 (a multiple of it)"));

    /** A circumference as written in JSON, resolved (see {@link #CIRCUMFERENCE}). */
    public static int resolve(int c) {
        if (c > 16) return c;
        if (c > 0) { // a multiple of the Overworld's (the Sun: 2, Nov 30; the Nether: 1, Dec 5)
            int ow = com.spacemod.planet.Planets.get(net.minecraft.world.level.Level.OVERWORLD).circumference();
            if (ow <= 0) ow = 16384;
            return ow * c;
        }
        int ow = com.spacemod.planet.Planets.get(net.minecraft.world.level.Level.OVERWORLD).circumference();
        if (ow <= 0) ow = 16384;
        return ow / -c;
    }

    /**
     * Width of the cross-fade zone before the seam. Only 3D noises (caves, ores, aquifers, fine
     * terrain detail) still use it; all 2D noises are sampled on a cylinder and need no fade.
     */
    static int seamBand(int circumference) {
        return Math.min(512, circumference / 16);
    }

    /** Polar blend from the real latitude on the cube sphere: 0 below 62°, 1 above 78°. */
    static double polarFactor(int blockX, int blockZ, int circumference) {
        double lat = Math.abs(com.spacemod.planet.CubeSphere.of(circumference).latitude(blockX + SphereNoise.SAMPLE_OFFSET, blockZ + SphereNoise.SAMPLE_OFFSET));
        return smooth((lat - 62.0) / 16.0);
    }

    static double smooth(double t) {
        t = Mth.clamp(t, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    /** Noise samplers that read the block position directly. */
    private static final Set<ResourceLocation> NOISE_LEAVES = Set.of(
            ResourceLocation.withDefaultNamespace("noise"),
            ResourceLocation.withDefaultNamespace("shifted_noise"),
            ResourceLocation.withDefaultNamespace("shift_a"),
            ResourceLocation.withDefaultNamespace("shift_b"),
            ResourceLocation.withDefaultNamespace("shift"),
            ResourceLocation.withDefaultNamespace("weird_scaled_sampler"),
            ResourceLocation.withDefaultNamespace("old_blended_noise"),
            ResourceLocation.withDefaultNamespace("end_islands"));

    static boolean isNoiseLeaf(DensityFunction f) {
        // References to named density functions (and our own wrappers) are never leaves.
        // HolderHolder.codec() throws, so check for it before asking for the type.
        if (f instanceof DensityFunctions.HolderHolder || f instanceof Leaf || f instanceof Polar || f instanceof Root
                || f instanceof SphereNoise) {
            return false;
        }
        ResourceLocation type;
        try {
            type = BuiltInRegistries.DENSITY_FUNCTION_TYPE.getKey(f.codec().codec());
        } catch (UnsupportedOperationException e) {
            return false; // runtime-only node types without a codec
        }
        return type != null && NOISE_LEAVES.contains(type);
    }

    // ------------------------------------------------------------------ role

    public enum Role implements StringRepresentable {
        /** Only wrap east-west. */
        NONE("none"),
        /** Solid/air density: flatten to an ocean floor at the poles. */
        TERRAIN("terrain"),
        /** Biome "depth" parameter matching the flat polar floor. */
        DEPTH("depth"),
        /** Biome temperature: freezing at the poles. */
        TEMPERATURE("temperature"),
        /** Biome continentalness: ocean at the poles. */
        CONTINENTS("continents");

        public static final Codec<Role> CODEC = StringRepresentable.fromEnum(Role::values);

        /** Y of the polar sea floor (sea level is 63, so ~23 blocks of frozen sea). */
        static final double POLAR_FLOOR_Y = 40.0;

        private final String id;

        Role(String id) {
            this.id = id;
        }

        @Override
        public String getSerializedName() {
            return id;
        }

        double target(int blockY) {
            return switch (this) {
                case TERRAIN -> Mth.clamp((POLAR_FLOOR_Y - blockY) / 24.0, -1.0, 1.0);
                case DEPTH -> (POLAR_FLOOR_Y - blockY) / 128.0;
                case TEMPERATURE -> -1.0;
                case CONTINENTS -> -0.3;
                case NONE -> 0.0;
            };
        }

        double targetMin() {
            return switch (this) {
                case TERRAIN -> -1.0;
                case DEPTH -> (POLAR_FLOOR_Y - 320.0) / 128.0;
                default -> target(0);
            };
        }

        double targetMax() {
            return switch (this) {
                case TERRAIN -> 1.0;
                case DEPTH -> (POLAR_FLOOR_Y + 64.0) / 128.0;
                default -> target(0);
            };
        }
    }

    // ------------------------------------------------------------------ root (what the JSON uses)

    /**
     * Marker placed in JSON. Disappears when the router is wired: mapAll() replaces it with the
     * leaf-wrapped tree (plus a {@link Polar} blend when it has a role).
     */
    /**
     * The circumference a world's terrain settings were made for: the first planet root in its
     * noise router, or 0 if there is none (a flat or vanilla-shaped world).
     */
    public static int circumference(net.minecraft.world.level.levelgen.NoiseGeneratorSettings settings) {
        net.minecraft.world.level.levelgen.NoiseRouter r = settings.noiseRouter();
        for (DensityFunction f : new DensityFunction[]{r.temperature(), r.continents(), r.finalDensity()}) {
            // router entries are decoded wrapped in a holder (DensityFunction.HOLDER_HELPER_CODEC)
            while (f instanceof DensityFunctions.HolderHolder h && h.function().isBound()) f = h.function().value();
            if (f instanceof Root root) return resolve(root.circumference());
        }
        return 0;
    }

    public record Root(DensityFunction argument, int circumference, Role role) implements DensityFunction {
        public static final MapCodec<Root> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                DensityFunction.HOLDER_HELPER_CODEC.fieldOf("argument").forGetter(Root::argument),
                CIRCUMFERENCE.fieldOf("circumference").forGetter(Root::circumference),
                Role.CODEC.optionalFieldOf("role", Role.NONE).forGetter(Root::role)
        ).apply(i, Root::new));
        public static final KeyDispatchDataCodec<Root> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        @Override
        public double compute(FunctionContext context) {
            return argument.compute(context);
        }

        @Override
        public void fillArray(double[] array, ContextProvider contextProvider) {
            argument.fillArray(array, contextProvider);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            int c = resolve(circumference);
            DensityFunction wrapped = argument.mapAll(f -> {
                // Every noise sampler is sampled at the block's real point on the sphere, so
                // terrain agrees across every edge and corner.
                SphereNoise sphere = SphereNoise.tryConvert(f, c);
                if (sphere != null) return sphere;
                if (f instanceof DensityFunctions.WeirdScaledSampler w) { // spaghetti caves
                    return new SphereSampled.Weird(w.input(), w.noise(), w.rarityValueMapper(), c);
                }
                // old_blended_noise, shift, end_islands: leaves with no inputs
                return isNoiseLeaf(f) ? new SphereSampled.Point(f, c) : f;
            });
            if (role != Role.NONE) {
                wrapped = new Polar(wrapped, c, role);
            }
            return wrapped.mapAll(visitor);
        }

        @Override
        public double minValue() {
            return argument.minValue();
        }

        @Override
        public double maxValue() {
            return argument.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return CODEC;
        }
    }

    // ------------------------------------------------------------------ east-west wrap

    /** Samples its noise at X wrapped into [-C/2, C/2), cross-fading into the next lap near the seam. */
    public record Leaf(DensityFunction argument, int circumference) implements DensityFunction {
        public static final MapCodec<Leaf> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                DensityFunction.HOLDER_HELPER_CODEC.fieldOf("argument").forGetter(Leaf::argument),
                CIRCUMFERENCE.fieldOf("circumference").forGetter(Leaf::circumference)
        ).apply(i, Leaf::new));
        public static final KeyDispatchDataCodec<Leaf> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        @Override
        public double compute(FunctionContext context) {
            int x = context.blockX();
            int half = circumference / 2;
            int xc = Math.floorMod(x + half, circumference) - half;
            int band = seamBand(circumference);
            int bandStart = half - band;

            // Fast path (almost everywhere): pass the real context so vanilla caches still apply.
            double here = xc == x
                    ? argument.compute(context)
                    : argument.compute(new SinglePointContext(xc, context.blockY(), context.blockZ()));
            if (xc < bandStart) {
                return here;
            }
            // Seam zone: fade toward the start of the world so that X = C/2 matches X = -C/2.
            double next = argument.compute(new SinglePointContext(xc - circumference, context.blockY(), context.blockZ()));
            double t = smooth((xc - bandStart) / (double) band);
            return here + (next - here) * t;
        }

        @Override
        public void fillArray(double[] array, ContextProvider contextProvider) {
            contextProvider.fillAllDirectly(array, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            return visitor.apply(new Leaf(argument.mapAll(visitor), circumference));
        }

        @Override
        public double minValue() {
            return argument.minValue();
        }

        @Override
        public double maxValue() {
            return argument.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return CODEC;
        }
    }

    // ------------------------------------------------------------------ poles

    /** Blends toward the role's polar target value above ~70° latitude. */
    public record Polar(DensityFunction argument, int circumference, Role role) implements DensityFunction {
        public static final MapCodec<Polar> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                DensityFunction.HOLDER_HELPER_CODEC.fieldOf("argument").forGetter(Polar::argument),
                CIRCUMFERENCE.fieldOf("circumference").forGetter(Polar::circumference),
                Role.CODEC.fieldOf("role").forGetter(Polar::role)
        ).apply(i, Polar::new));
        public static final KeyDispatchDataCodec<Polar> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        @Override
        public double compute(FunctionContext context) {
            double t = polarFactor(context.blockX(), context.blockZ(), circumference);
            if (t <= 0.0) {
                return argument.compute(context);
            }
            double target = role.target(context.blockY());
            if (t >= 1.0) {
                return target;
            }
            double v = argument.compute(context);
            return v + (target - v) * t;
        }

        @Override
        public void fillArray(double[] array, ContextProvider contextProvider) {
            contextProvider.fillAllDirectly(array, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            return visitor.apply(new Polar(argument.mapAll(visitor), circumference, role));
        }

        @Override
        public double minValue() {
            return Math.min(argument.minValue(), role.targetMin());
        }

        @Override
        public double maxValue() {
            return Math.max(argument.maxValue(), role.targetMax());
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return CODEC;
        }
    }
}
