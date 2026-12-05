package com.spacemod.worldgen;

import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.Planets;
import com.spacemod.seam.Seam;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;

import java.util.List;
import java.util.TreeSet;

/**
 * Vanilla's "flat" 2D noises re-pointed at the sphere: surface patches (coarse dirt, gravel,
 * stone, badlands bands and pillars, icebergs), freezing and snow (biome temperature noise) and
 * flower/grass patch density.
 *
 * Vanilla samples these at the block's (x, z). On the cube sphere, the block across a turned edge
 * has an unrelated (x, z), so every pattern stopped in a straight line at those edges. Here each
 * one is sampled at the block centre's real 3D point Q = P * R instead (in blocks), so patterns
 * continue across every edge, corner, pole and the east-west seam. The noises are isotropic, so
 * patches keep their vanilla size and look.
 */
public final class SphereSurface {
    private SphereSurface() {}

    /** The round Overworld's circumference: biome and placement noises have no level to ask. */
    public static int globalCircumference() {
        com.spacemod.planet.Planet p = Planets.get(net.minecraft.world.level.Level.OVERWORLD);
        return p == null ? 0 : p.circumference();
    }

    /** The block centre's 3D point in blocks, or null if (x, z) is not a planet position. */
    static V3 point(int circumference, int x, int z) {
        if (circumference <= 0 || !Seam.foldableZ(z)) return null;
        CubeSphere s = CubeSphere.of(circumference);
        return s.point(x + 0.5, z + 0.5).scale(s.radius());
    }

    // ------------------------------------------------------------------ surface (NormalNoise)

    /** Circumference of the world whose surface this thread is building (0 = none / flat). */
    private static final ThreadLocal<int[]> BUILDING = ThreadLocal.withInitial(() -> new int[1]);

    public static void enter(int circumference) {
        BUILDING.get()[0] = circumference;
    }

    public static int current() {
        return BUILDING.get()[0];
    }

    /** Vanilla: noise.getValue(x * scale, 0, z * scale). */
    public static double normal(NormalNoise noise, int circumference, int x, int z, double scale) {
        V3 q = point(circumference, x, z);
        if (q == null) return noise.getValue(x * scale, 0.0, z * scale);
        return noise.getValue(q.x() * scale, q.y() * scale, q.z() * scale);
    }

    // ------------------------------------------------------------------ biome / placement (simplex)

    /**
     * 3D counterpart of a vanilla PerlinSimplexNoise: same seed, octaves and weights, with 3D
     * simplex octaves in place of 2D ones (both return about -1..1 per octave).
     */
    public static final class Octaves {
        private final SimplexNoise[] levels;
        private final double inputFactor, valueFactor;

        Octaves(long seed, List<Integer> octaves) {
            RandomSource random = new WorldgenRandom(new LegacyRandomSource(seed));
            TreeSet<Integer> set = new TreeSet<>(octaves);
            int lo = -set.first(), hi = set.last(), n = lo + hi + 1;
            if (hi != 0) throw new IllegalArgumentException("only octave sets ending at 0 are needed");
            levels = new SimplexNoise[n];
            levels[0] = new SimplexNoise(random);
            for (int i = 1; i < n; i++) {
                if (set.contains(-i)) levels[i] = new SimplexNoise(random);
                else random.consumeCount(262);
            }
            inputFactor = 1.0;
            valueFactor = 1.0 / (Math.pow(2.0, n) - 1.0);
        }

        double value(double x, double y, double z) {
            double sum = 0.0, f = inputFactor, w = valueFactor;
            for (SimplexNoise level : levels) {
                if (level != null) sum += level.getValue(x * f, y * f, z * f) * w;
                f /= 2.0;
                w *= 2.0;
            }
            return sum;
        }
    }

    /** Vanilla Biome.TEMPERATURE_NOISE (seed 1234, octave 0). */
    public static final Octaves TEMPERATURE = new Octaves(1234L, List.of(0));
    /** Vanilla Biome.FROZEN_TEMPERATURE_NOISE (seed 3456, octaves -2..0). */
    public static final Octaves FROZEN_TEMPERATURE = new Octaves(3456L, List.of(-2, -1, 0));
    /** Vanilla Biome.BIOME_INFO_NOISE (seed 2345, octave 0). */
    public static final Octaves BIOME_INFO = new Octaves(2345L, List.of(0));

    /**
     * The sphere value of a vanilla 2D simplex noise read at (x * scale, z * scale), or NaN if
     * this block is not a planet position (then the caller uses vanilla's value).
     */
    public static double simplex(Octaves noise, BlockPos pos, double scale) {
        V3 q = point(globalCircumference(), pos.getX(), pos.getZ());
        if (q == null) return Double.NaN;
        return noise.value(q.x() * scale, q.y() * scale, q.z() * scale);
    }
}
