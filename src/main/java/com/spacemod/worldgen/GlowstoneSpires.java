package com.spacemod.worldgen;

import com.spacemod.SpaceMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Glowstone in the open Nether (Dec 8, user: "can we add glowstone to the nether"). Vanilla's
 * glowstone only grows down from a netherrack ceiling, and our Nether has none (open sky, Dec 5),
 * so it almost never appeared. Here:
 *  - glowstone spires (this feature): glowing crystal clusters growing up from the ground, 2 to 6
 *    blocks tall (Dec 10: toned down from 3-10, and from 1 in 3 chunks to 1 in 12), tapering, grown like vanilla's blobs (each new block touches exactly one other)
 *    but upwards; not on lava;
 *  - glowstone veins in the rock (a vanilla ore feature, data/spacemod/worldgen), showing in cliffs
 *    and cut ground;
 * both added to every Nether biome by a NeoForge biome modifier
 * (data/spacemod/neoforge/biome_modifier/nether_glowstone_*.json).
 */
public final class GlowstoneSpires extends Feature<NoneFeatureConfiguration> {
    public static final DeferredRegister<Feature<?>> FEATURES = DeferredRegister.create(Registries.FEATURE, SpaceMod.MODID);
    public static final DeferredHolder<Feature<?>, GlowstoneSpires> SPIRE = FEATURES.register("glowstone_spire",
            () -> new GlowstoneSpires());

    public static void register(IEventBus modBus) {
        FEATURES.register(modBus);
    }

    public GlowstoneSpires() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        WorldGenLevel level = ctx.level();
        BlockPos origin = ctx.origin();
        RandomSource r = ctx.random();
        if (!level.isEmptyBlock(origin)) return false;
        BlockPos below = origin.below();
        BlockState ground = level.getBlockState(below);
        if (!ground.getFluidState().isEmpty() || !ground.isFaceSturdy(level, below, Direction.UP)) return false; // not on lava
        int h = 2 + r.nextInt(5); // 2-6 tall (Dec 10: was 3-10, "tone down how much glowstone spawns")
        BlockState glow = Blocks.GLOWSTONE.defaultBlockState();
        // the core: a column, sometimes leaning a block
        BlockPos.MutableBlockPos p = origin.mutable();
        for (int y = 0; y < h; y++) {
            if (y > 2 && r.nextInt(4) == 0) p.move(Direction.Plane.HORIZONTAL.getRandomDirection(r));
            if (!level.isEmptyBlock(p)) break;
            level.setBlock(p, glow, 2);
            p.move(Direction.UP);
        }
        // the crystals round it: each new block touching exactly one glowstone, narrower higher up
        int tries = 40 + 20 * h;
        for (int i = 0; i < tries; i++) {
            int dy = r.nextInt(h + 1);
            int reach = Math.max(1, (h - dy) / 2 + 1);
            int dx = r.nextInt(reach + 1) - r.nextInt(reach + 1), dz = r.nextInt(reach + 1) - r.nextInt(reach + 1);
            BlockPos q = origin.offset(dx, dy, dz);
            if (!level.isEmptyBlock(q)) continue;
            int touching = 0;
            for (Direction d : Direction.values()) if (level.getBlockState(q.relative(d)).is(Blocks.GLOWSTONE)) touching++;
            if (touching == 1) level.setBlock(q, glow, 2);
        }
        return true;
    }
}
