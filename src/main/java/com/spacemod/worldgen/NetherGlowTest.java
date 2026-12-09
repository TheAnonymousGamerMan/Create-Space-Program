package com.spacemod.worldgen;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test glowstone (Dec 8): the Nether's glowstone. The spire feature is registered, its
 * placed features (spires and veins) exist, every Nether biome has both in its generation (from
 * the biome modifiers) at their steps; and, in the Nether, counts the glowstone in the loaded
 * chunks round you (new chunks only: ones made before this change have none). The sky colour is
 * checked by /spacemod test sky (client) when you're in the Nether. PASSED or the problems.
 */
public final class NetherGlowTest {
    private NetherGlowTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("glowstone").executes(NetherGlowTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            SpaceMod.LOGGER.error("[glowstone] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            SpaceMod.LOGGER.info("[glowstone] {}", l);
        }
        String end = problems.isEmpty() ? "Glowstone test PASSED" : "Glowstone test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        SpaceMod.LOGGER.info("[glowstone] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void check(CommandSourceStack src, List<String> lines, List<String> problems) {
        if (GlowstoneSpires.SPIRE.get() == null) problems.add("the glowstone spire feature isn't registered");
        var access = src.getServer().registryAccess();
        var placed = access.registryOrThrow(Registries.PLACED_FEATURE);
        var biomes = access.registryOrThrow(Registries.BIOME);
        ResourceKey<PlacedFeature> spire = ResourceKey.create(Registries.PLACED_FEATURE, SpaceMod.id("glowstone_spire"));
        ResourceKey<PlacedFeature> vein = ResourceKey.create(Registries.PLACED_FEATURE, SpaceMod.id("glowstone_vein"));
        if (placed.getHolder(spire).isEmpty()) problems.add("no placed feature spacemod:glowstone_spire");
        if (placed.getHolder(vein).isEmpty()) problems.add("no placed feature spacemod:glowstone_vein");
        for (ResourceKey<Biome> bk : List.of(Biomes.NETHER_WASTES, Biomes.SOUL_SAND_VALLEY, Biomes.WARPED_FOREST, Biomes.CRIMSON_FOREST, Biomes.BASALT_DELTAS)) {
            var b = biomes.getHolder(bk);
            if (b.isEmpty()) { problems.add("no biome " + bk.location()); continue; }
            var steps = b.get().value().getGenerationSettings().features();
            boolean hasSpire = has(steps, GenerationStep.Decoration.VEGETAL_DECORATION.ordinal(), spire);
            boolean hasVein = has(steps, GenerationStep.Decoration.UNDERGROUND_ORES.ordinal(), vein);
            if (!hasSpire || !hasVein) problems.add(bk.location().getPath() + " is missing " + (!hasSpire ? "the spires" : "") + (!hasSpire && !hasVein ? " and " : "") + (!hasVein ? "the veins" : ""));
        }
        lines.add("Spires and veins are in all five Nether biomes' generation (if no problems are listed)");
        ServerPlayer p = src.getPlayer();
        if (p != null && p.level() instanceof ServerLevel level && level.dimension().equals(Level.NETHER)) {
            ChunkPos cp = p.chunkPosition();
            int chunks = 0, glow = 0, withGlow = 0;
            for (int dx = -6; dx <= 6; dx++) for (int dz = -6; dz <= 6; dz++) {
                LevelChunk ch = level.getChunkSource().getChunkNow(cp.x + dx, cp.z + dz);
                if (ch == null) continue;
                chunks++;
                int n = 0;
                BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
                for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                    int top = ch.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z);
                    for (int y = Math.max(level.getMinBuildHeight(), 10); y <= top + 1; y++) {
                        q.set(ch.getPos().getMinBlockX() + x, y, ch.getPos().getMinBlockZ() + z);
                        if (ch.getBlockState(q).is(Blocks.GLOWSTONE)) n++;
                    }
                }
                glow += n;
                if (n > 0) withGlow++;
            }
            lines.add(String.format("Round you: %d glowstone blocks in %d of %d loaded chunks (chunks made before this change have none)", glow, withGlow, chunks));
        } else {
            lines.add("(In the Nether this also counts the glowstone round you.)");
        }
    }

    private static boolean has(List<net.minecraft.core.HolderSet<PlacedFeature>> steps, int step, ResourceKey<PlacedFeature> key) {
        if (step >= steps.size()) return false;
        for (Holder<PlacedFeature> h : steps.get(step)) if (h.is(key)) return true;
        return false;
    }
}
