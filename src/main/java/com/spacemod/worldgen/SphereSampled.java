package com.spacemod.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.CubeSphere.V3;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;

/**
 * The vanilla noise nodes that {@link SphereNoise} can't rebuild, sampled on the sphere.
 *
 * Both sample at the block's real 3D point Q = P * (R + y) (in blocks, like vanilla's
 * block coordinates). Every block is therefore sampled at its true place on the planet, so these
 * layers agree across every edge, corner, pole and the east-west seam.
 */
public final class SphereSampled {
    private SphereSampled() {}

    private static final Codec<Integer> CIRCUMFERENCE = Codec.intRange(256, 1 << 24);

    /** The block's 3D point in blocks: P * (R + y). */
    static V3 point3d(DensityFunction.FunctionContext context, int circumference) {
        CubeSphere sphere = CubeSphere.of(circumference);
        V3 p = sphere.point(context.blockX() + SphereNoise.SAMPLE_OFFSET, context.blockZ() + SphereNoise.SAMPLE_OFFSET);
        return p.scale(sphere.radius() + context.blockY());
    }

    /**
     * A leaf (no density inputs: old_blended_noise, shift, end_islands) that reads only integer
     * block coordinates. It is given the nearest integer 3D point; it is a low-frequency noise
     * that vanilla itself only samples on a 4 x 8 x 4 cell grid, so rounding changes nothing
     * visible, and both sides of an edge round the same point the same way.
     */
    public record Point(DensityFunction argument, int circumference) implements DensityFunction {
        public static final MapCodec<Point> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                DensityFunction.HOLDER_HELPER_CODEC.fieldOf("argument").forGetter(Point::argument),
                CIRCUMFERENCE.fieldOf("circumference").forGetter(Point::circumference)
        ).apply(i, Point::new));
        public static final KeyDispatchDataCodec<Point> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        @Override
        public double compute(FunctionContext context) {
            V3 q = point3d(context, circumference);
            return argument.compute(new SinglePointContext(
                    (int) Math.round(q.x()), (int) Math.round(q.y()), (int) Math.round(q.z())));
        }

        @Override
        public void fillArray(double[] array, ContextProvider contextProvider) {
            contextProvider.fillAllDirectly(array, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            // argument.mapAll lets the wiring visitor seed old_blended_noise (withNewRandom).
            return visitor.apply(new Point(argument.mapAll(visitor), circumference));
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

    /**
     * minecraft:weird_scaled_sampler (spaghetti caves). Same formula as vanilla, with the input
     * evaluated at the real block and the noise sampled at the sphere point (no rounding).
     */
    public record Weird(DensityFunction input, DensityFunction.NoiseHolder noise,
                        DensityFunctions.WeirdScaledSampler.RarityValueMapper rarityValueMapper,
                        int circumference) implements DensityFunction {
        public static final MapCodec<Weird> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                DensityFunction.HOLDER_HELPER_CODEC.fieldOf("input").forGetter(Weird::input),
                DensityFunction.NoiseHolder.CODEC.fieldOf("noise").forGetter(Weird::noise),
                DensityFunctions.WeirdScaledSampler.RarityValueMapper.CODEC.fieldOf("rarity_value_mapper").forGetter(Weird::rarityValueMapper),
                CIRCUMFERENCE.fieldOf("circumference").forGetter(Weird::circumference)
        ).apply(i, Weird::new));
        public static final KeyDispatchDataCodec<Weird> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        private double transform(FunctionContext context, double value) {
            double rarity = rarityValueMapper.mapper.get(value);
            V3 q = point3d(context, circumference);
            return rarity * Math.abs(noise.getValue(q.x() / rarity, q.y() / rarity, q.z() / rarity));
        }

        @Override
        public double compute(FunctionContext context) {
            return transform(context, input.compute(context));
        }

        @Override
        public void fillArray(double[] array, ContextProvider contextProvider) {
            input.fillArray(array, contextProvider);
            for (int i = 0; i < array.length; i++) {
                array[i] = transform(contextProvider.forIndex(i), array[i]);
            }
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            return visitor.apply(new Weird(input.mapAll(visitor), visitor.visitNoise(noise), rarityValueMapper, circumference));
        }

        @Override
        public double minValue() {
            return 0.0;
        }

        @Override
        public double maxValue() {
            return rarityValueMapper.maxRarity * noise.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return CODEC;
        }
    }
}
