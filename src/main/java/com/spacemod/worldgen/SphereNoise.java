package com.spacemod.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.CubeSphere.V3;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.Mth;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;

import javax.annotation.Nullable;

/**
 * A vanilla noise sampled at the block's real position on the planet instead of on a flat plane.
 *
 * The block column (x, z) becomes a point P on the unit sphere (see {@link CubeSphere}); height
 * goes straight out from the centre. Vanilla samples noise(x*s, y*sy, z*s); we sample at
 *   Q = P * (R * s + y * sy)          (R = planet radius in blocks)
 * so moving one block along the ground moves the noise by s, and one block up moves it by sy,
 * exactly like vanilla, but the result is continuous over the whole sphere: across every cube
 * edge, over the poles, and around the east-west seam. Caves, ores, aquifers, biomes and land
 * shape all join up everywhere.
 *
 * Domain warp (shifted_noise) is applied in the tangent plane using a frame built around the
 * axis (1,1,1). That frame spins around the two cube corners on the axis, so within
 * WARP_BLEND blocks of them it is blended into a fixed frame, which makes the warp continuous
 * everywhere. Corners get ordinary terrain; nothing is forced or hidden there.
 */
public record SphereNoise(DensityFunction shiftX, DensityFunction shiftY, DensityFunction shiftZ,
                          double xzScale, double yScale, DensityFunction.NoiseHolder noise,
                          int circumference, Kind kind) implements DensityFunction {

    public enum Kind implements StringRepresentable {
        /** minecraft:noise */
        NOISE("noise"),
        /** minecraft:shifted_noise (domain-warped by shift_x / shift_y / shift_z) */
        SHIFTED("shifted"),
        /** minecraft:shift_a: offset noise at (x/4, 0, z/4) */
        SHIFT_A("shift_a"),
        /** minecraft:shift_b: offset noise at (z/4, x/4, 0) */
        SHIFT_B("shift_b");

        public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);
        private final String id;

        Kind(String id) {
            this.id = id;
        }

        @Override
        public String getSerializedName() {
            return id;
        }
    }

    public static final MapCodec<SphereNoise> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("shift_x").forGetter(SphereNoise::shiftX),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("shift_y").forGetter(SphereNoise::shiftY),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("shift_z").forGetter(SphereNoise::shiftZ),
            Codec.DOUBLE.fieldOf("xz_scale").forGetter(SphereNoise::xzScale),
            Codec.DOUBLE.fieldOf("y_scale").forGetter(SphereNoise::yScale),
            DensityFunction.NoiseHolder.CODEC.fieldOf("noise").forGetter(SphereNoise::noise),
            Codec.INT.fieldOf("circumference").forGetter(SphereNoise::circumference),
            Kind.CODEC.fieldOf("kind").forGetter(SphereNoise::kind)
    ).apply(i, SphereNoise::new));
    public static final KeyDispatchDataCodec<SphereNoise> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

    /** Axis of the warp frame; its two singular points are the cube corners (+1,+1,+1) and (-1,-1,-1). */
    private static final V3 WARP_AXIS = new V3(1, 1, 1).normalize();

    /** Fixed tangent frame used near the two axis corners (both vectors are perpendicular to the axis). */
    private static final V3 FIXED_A = new V3(1, -1, 0).normalize();
    private static final V3 FIXED_B = WARP_AXIS.cross(FIXED_A);
    /** Within this many blocks of the axis corners the spinning frame is blended into the fixed one. */
    private static final double WARP_BLEND_INNER = 96.0;
    private static final double WARP_BLEND = 320.0;

    /**
     * Where in a block's square its noise is sampled (0 = min corner, 0.5 = centre). Shared by
     * every sphere sampler; mutable only so the corner test can measure the alternatives.
     *
     * Centre: vanilla fills each block by interpolating its 4-block cell, so a block's terrain
     * effectively comes from (block + offset). Only 0.5 puts that at the block's true centre on
     * both sides of a turned edge; 0 shifts it half a block diagonally in each face's own frame,
     * which across a turn is a one-block shift and shows as 2-3 block steps on slopes. (The cost
     * of 0.5, cell corners not lining up across a turn, only matters where the slope bends.)
     */
    public static volatile double SAMPLE_OFFSET = 0.5;

    /** Converts a vanilla noise node, or returns null if it isn't one we handle. */
    @Nullable
    static SphereNoise tryConvert(DensityFunction f, int circumference) {
        DensityFunction zero = DensityFunctions.zero();
        if (f instanceof DensityFunctions.Noise n) {
            return new SphereNoise(zero, zero, zero, n.xzScale(), n.yScale(), n.noise(), circumference, Kind.NOISE);
        }
        if (f instanceof DensityFunctions.ShiftedNoise s) {
            return new SphereNoise(s.shiftX(), s.shiftY(), s.shiftZ(), s.xzScale(), s.yScale(), s.noise(), circumference, Kind.SHIFTED);
        }
        if (f instanceof DensityFunctions.ShiftA a) {
            return new SphereNoise(zero, zero, zero, 0.25, 0.0, a.offsetNoise(), circumference, Kind.SHIFT_A);
        }
        if (f instanceof DensityFunctions.ShiftB b) {
            return new SphereNoise(zero, zero, zero, 0.25, 0.0, b.offsetNoise(), circumference, Kind.SHIFT_B);
        }
        return null;
    }

    @Override
    public double compute(FunctionContext context) {
        CubeSphere sphere = CubeSphere.of(circumference);
        V3 p = sphere.point(context.blockX() + SAMPLE_OFFSET, context.blockZ() + SAMPLE_OFFSET);
        double reach = sphere.radius() * xzScale + context.blockY() * yScale;
        V3 q = p.scale(reach);

        double value = switch (kind) {
            case NOISE -> noise.getValue(q.x(), q.y(), q.z());
            case SHIFTED -> {
                // Warp in noise units, like vanilla: sideways in the tangent plane, shiftY outward.
                double sx = shiftX.compute(context), sz = shiftZ.compute(context);
                V3 w = p.scale(shiftY.compute(context));
                double axial = Math.abs(p.dot(WARP_AXIS));
                double dist = Math.acos(Math.min(1.0, axial)) * sphere.radius();
                double k = smooth((WARP_BLEND - dist) / (WARP_BLEND - WARP_BLEND_INNER)); // 1 at the axis corners
                if (k < 1.0) {
                    V3 t1 = WARP_AXIS.cross(p).normalize();
                    V3 t2 = p.cross(t1);
                    w = w.add(t1.scale(sx * (1.0 - k))).add(t2.scale(sz * (1.0 - k)));
                }
                if (k > 0.0) {
                    w = w.add(FIXED_A.scale(sx * k)).add(FIXED_B.scale(sz * k)); // near-tangent there
                }
                V3 r = q.add(w);
                yield noise.getValue(r.x(), r.y(), r.z());
            }
            case SHIFT_A -> noise.getValue(q.x(), q.y(), q.z()) * 4.0;
            case SHIFT_B -> noise.getValue(q.z(), q.x(), q.y()) * 4.0;
        };

        return value;
    }

    private static double smooth(double t) {
        t = Mth.clamp(t, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    @Override
    public void fillArray(double[] array, ContextProvider contextProvider) {
        contextProvider.fillAllDirectly(array, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new SphereNoise(shiftX.mapAll(visitor), shiftY.mapAll(visitor), shiftZ.mapAll(visitor),
                xzScale, yScale, visitor.visitNoise(noise), circumference, kind));
    }

    @Override
    public double minValue() {
        return -maxValue();
    }

    @Override
    public double maxValue() {
        double m = noise.maxValue();
        return kind == Kind.SHIFT_A || kind == Kind.SHIFT_B ? m * 4.0 : m;
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return CODEC;
    }
}
