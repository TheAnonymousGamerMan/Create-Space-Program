package com.spacemod.planet;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.TransferPlanner;
import com.spacemod.space.HandOff;
import com.spacemod.worldgen.NetherTerrain;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test nether (Dec 5): the Nether as a planet in Venus's place. Checks:
 *  - it is round, the Overworld's size, with an open sky (no roof, sky light), nether rules
 *    (ultrawarm, piglin safe) and its own sky effects;
 *  - gravity: the Overworld's, for ships, players and orbits;
 *  - its orbit: inside the Overworld's, no sphere of influence overlapping another planet's, its
 *    year and solar day (from the sky model), and a transfer window from the Overworld whose Hohmann
 *    coast reaches it; and the automatic planner from a low Overworld orbit gets there;
 *  - air like the Overworld's, no water weather, a dimension to come down to;
 *  - no nether portals: an obsidian frame built for the test and lit makes no portal (then it is
 *    taken away again);
 *  - the terrain over the whole sphere (lava seas, all five biomes) and that the world's biome
 *    source picks the same biomes as the terrain expects;
 *  - standing on the Nether: the ground under you against the terrain function.
 * PASSED or the problems.
 */
public final class NetherTest {
    private NetherTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("nether").executes(NetherTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[nether] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[nether] {}", l);
        }
        String end = problems.isEmpty() ? "Nether test PASSED" : "Nether test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[nether] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void check(CommandSourceStack src, List<String> lines, List<String> problems) {
        // ---- the planet and its dimension
        Planet nether = Planets.round(Level.NETHER);
        Planet ow = Planets.get(Level.OVERWORLD);
        ServerLevel level = src.getServer().getLevel(Level.NETHER);
        if (level == null) { problems.add("no Nether dimension in this world"); return; }
        if (nether == null) {
            problems.add("the Nether isn't a round planet in this world (a world made before Dec 5 keeps its old Nether; make a new world)");
            return;
        }
        if (ow != null && ow.isRound() && nether.circumference() != ow.circumference())
            problems.add("the Nether's circumference " + nether.circumference() + " isn't the Overworld's " + ow.circumference());
        var type = level.dimensionType();
        if (type.hasCeiling()) problems.add("the Nether still has a roof");
        if (!type.hasSkyLight()) problems.add("the Nether has no sky light");
        if (!type.ultraWarm()) problems.add("the Nether isn't ultrawarm (water would stay)");
        if (!type.piglinSafe()) problems.add("piglins would turn into zombies in the Nether");
        if (type.coordinateScale() != 1.0) problems.add("the Nether's coordinate scale isn't 1");
        if (!type.effectsLocation().equals(com.spacemod.SpaceMod.id("nether"))) problems.add("the Nether's sky effects are " + type.effectsLocation());
        lines.add(String.format("Nether: equator %d blocks (radius %.0f), open sky, ultrawarm, sea level %d", nether.circumference(), nether.radius(), level.getSeaLevel()));

        // ---- gravity
        SolarSystem s = Celestial.system();
        SolarSystem.Body b = s.nether, e = s.overworld;
        double g = Flight.gravity(level);
        if (Math.abs(g - SolarSystem.OVERWORLD_GRAVITY) > 0.05) problems.add(String.format("ship gravity in the Nether is %.2f m/s² (wanted the Overworld's %.1f)", g, SolarSystem.OVERWORLD_GRAVITY));
        if (Math.abs(Planets.NETHER.gravity() - 1.0) > 1e-9) problems.add("players' gravity in the Nether isn't the Overworld's");
        if (Math.abs(b.radius - nether.radius()) > 1) problems.add(String.format("the solar system's Nether radius %.1f vs the planet's %.1f", b.radius, nether.radius()));
        if (Math.abs(b.mu - e.mu) > 1e-6 * e.mu) problems.add("the Nether's GM isn't the Overworld's");
        PlanetFrame pf = Flight.frame(level);
        if (pf != null && Math.abs(pf.mu - b.mu) > 1e-3 * b.mu) problems.add("the Nether's dimension pulls with another GM than its orbits");

        // ---- orbit
        if (b.parent != s.sun) problems.add("the Nether doesn't go round the Sun");
        if (!(b.orbit.a() < e.orbit.a())) problems.add("the Nether isn't inside the Overworld's orbit");
        for (SolarSystem.Body o : s.bodies()) {
            if (o == b || o.parent != s.sun) continue;
            double gap = Math.abs(o.orbit.a() - b.orbit.a());
            if (b.soi + o.soi >= gap) problems.add(String.format("the Nether's and %s's spheres of influence overlap", o.name));
        }
        if (s.soiAt(b.position(1000), 1000) != b) problems.add("the Nether's centre isn't inside its own sphere of influence");
        double yearRatio = b.orbit.period() / e.orbit.period();
        double day = s.solarDay(b);
        if (Math.abs(day - SolarSystem.NETHER_SOLAR_DAY) > 0.5) problems.add(String.format("solar day %.1f s, wanted %.0f", day, SolarSystem.NETHER_SOLAR_DAY));
        double t0 = src.getServer().overworld().getGameTime() / 20.0;
        D3 a1 = Celestial.sunBody(Level.NETHER, t0), a2 = Celestial.sunBody(Level.NETHER, t0 + day);
        double sameAngle = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, a1.normalize().dot(a2.normalize())))));
        if (sameAngle > 1.0) problems.add(String.format("after one solar day the Sun is %.2f degrees off in the Nether's sky", sameAngle));
        if (Celestial.bodyOf(Level.NETHER) != b) problems.add("the sky doesn't know the Nether's dimension is the Nether");
        lines.add(String.format("Orbit: %.0f km from the Sun (Overworld %.0f km), year %.0f s = %.2f Overworld years, sphere of influence %.1f km; solar day %.0f s; the Sun %.1f° across",
                b.orbit.a() / 1000, e.orbit.a() / 1000, b.orbit.period(), yearRatio, b.soi / 1000, day, Math.toDegrees(2 * Math.asin(s.sun.radius / b.orbit.a()))));

        // ---- the transfer window from the Overworld, and the planner
        double[] w = s.nextHohmann(e, b, t0);
        D3 r0 = e.position(w[0]), v0dir = e.velocity(w[0]).normalize();
        double mu = s.sun.mu, r1 = e.orbit.a(), r2 = b.orbit.a();
        double vT = Math.sqrt(mu * (2 / r1 - 2 / (r1 + r2)));
        Kepler.State arr = Kepler.propagate(mu, r0, v0dir.scale(vT), w[1]);
        double miss = arr.r().sub(b.position(w[0] + w[1])).length();
        if (miss > 0.5 * b.soi) problems.add(String.format("a transfer from the window misses the Nether by %.1f km", miss / 1000));
        double park = e.radius + HandOff.hUp(e) + 100;
        TransferPlanner.Plan plan = TransferPlanner.plan(s, e, b, t0, new D3(park, 0, 0), new D3(0, 0, Math.sqrt(e.mu / park)), 700);
        if (!plan.ok()) problems.add("the planner can't get from a low Overworld orbit to the Nether: " + plan.note());
        lines.add(String.format("Next window in %.0f min (every %.0f min), Hohmann %.0f min; planner from a %.0f m Overworld orbit: %s",
                (w[0] - t0) / 60, s.synodic(e, b) / 60, w[1] / 60, park - e.radius, plan.ok() ? String.format("%.1f m/s, there in %.1f h", plan.dv(), (plan.arrive() - t0) / 3600) : "failed"));

        // ---- air, weather, hand-off
        Atmosphere.Air air = Atmosphere.of(Level.NETHER), owAir = Atmosphere.of(Level.OVERWORLD);
        if (!air.any()) problems.add("the Nether has no air");
        else if (Math.abs(air.density(0) - owAir.density(0)) > 1e-9 || Math.abs(air.ceiling() - owAir.ceiling()) > 1e-9)
            problems.add("the Nether's air isn't like the Overworld's");
        if (!Planets.hasAir(Level.NETHER)) problems.add("clients would draw the Nether airless");
        if (com.spacemod.weather.WeatherLocal.applies(level)) problems.add("the water weather would run in the Nether");
        if (level.isRaining() && level.getRainLevel(1) > 0) problems.add("it rains in the Nether");
        if (!Level.NETHER.equals(HandOff.dimensionOf(b))) problems.add("ships coming down to the Nether have no dimension to go to");
        if (HandOff.hDown(b) <= Flight.atmosphereTop(level) - level.getSeaLevel())
            problems.add("the Nether's hand-off is below its air's top");
        lines.add(String.format("Air: %.4f at the datum (as the Overworld), top %.0f m; hand-off up %.0f m, down %.0f m; no rain",
                air.density(0), air.ceiling(), HandOff.hUp(b), HandOff.hDown(b)));

        // ---- no nether portals
        portals(src, lines, problems);

        // ---- terrain over the whole sphere (equal-area points)
        double R = nether.radius();
        int n = 6000, lava = 0;
        int[] count = new int[NetherTerrain.BIOMES.length];
        double lo = 1e9, hi = -1e9;
        double golden = Math.PI * (3 - Math.sqrt(5));
        for (int i = 0; i < n; i++) {
            double y = 1 - 2 * (i + 0.5) / n, r = Math.sqrt(1 - y * y), th = golden * i;
            double px = r * Math.cos(th), pz = r * Math.sin(th);
            double z = NetherTerrain.relief(px, y, pz, R);
            lo = Math.min(lo, z); hi = Math.max(hi, z);
            if (z < 0) lava++;
            count[NetherTerrain.biome(NetherTerrain.temperature(px, y, pz, R), NetherTerrain.humidity(px, y, pz, R))]++;
        }
        double lavaShare = lava / (double) n;
        if (lavaShare < 0.2 || lavaShare > 0.5) problems.add(String.format("lava seas cover %.0f%% (wanted 20-50%%)", lavaShare * 100));
        if (lo < -40 || hi > 120) problems.add(String.format("terrain from %.0f to %.0f leaves the allowed -40..120", lo, hi));
        StringBuilder mix = new StringBuilder();
        for (int i = 0; i < count.length; i++) {
            double share = count[i] / (double) n;
            if (share < 0.08 || share > 0.4) problems.add(String.format("%s covers %.0f%% (wanted 8-40%%)", NetherTerrain.BIOMES[i], share * 100));
            mix.append(String.format("%s%s %.0f%%", i == 0 ? "" : ", ", NetherTerrain.BIOMES[i], share * 100));
        }
        lines.add(String.format("Terrain: %.0f to %.0f around the lava's level; lava seas %.0f%%; %s", lo, hi, lavaShare * 100, mix));

        // ---- the world's biome source picks what the terrain expects
        var gen = level.getChunkSource().getGenerator();
        var sampler = level.getChunkSource().randomState().sampler();
        int checked = 0, wrong = 0;
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < 300; i++) {
            int bx = rnd.nextInt(nether.circumference()) - nether.circumference() / 2, bz = rnd.nextInt(nether.circumference()) - nether.circumference() / 2;
            bx &= ~3; bz &= ~3;
            var holder = gen.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(bx), QuartPos.fromBlock(64), QuartPos.fromBlock(bz), sampler);
            String got = holder.unwrapKey().map(k -> k.location().getPath()).orElse("?");
            DensityFunction.SinglePointContext ctx = new DensityFunction.SinglePointContext(bx, 64, bz);
            String want = NetherTerrain.BIOMES[NetherTerrain.biome(NetherTerrain.Climate.INSTANCE.compute(ctx), NetherTerrain.Humidity.INSTANCE.compute(ctx))];
            checked++;
            if (!got.equals(want)) wrong++;
        }
        if (wrong > checked * 0.03) problems.add(String.format("the biome source disagrees with the terrain at %d of %d places", wrong, checked));
        lines.add(String.format("Biome source: agrees with the terrain at %d of %d places", checked - wrong, checked));

        // ---- where you stand, if in the Nether
        ServerPlayer p = src.getPlayer();
        if (p != null && p.level() == level) {
            int x = p.getBlockX(), z = p.getBlockZ();
            if (level.hasChunkAt(new BlockPos(x, 0, z))) {
                int ground = groundY(level, x, z);
                double wantY = NetherTerrain.height(x, z);
                double expect = Math.max(wantY, level.getSeaLevel() - 1); // under a lava sea: the lava's top
                if (Math.abs(ground - expect) > 6)
                    problems.add(String.format("ground under you at Y %d, the terrain says %.1f", ground, expect));
                var biome = level.getBiome(p.blockPosition()).unwrapKey().map(k -> k.location().toString()).orElse("?");
                lines.add(String.format("Here: ground Y %d (terrain %.1f), biome %s, block %s, sky light %d",
                        ground, wantY, biome, level.getBlockState(new BlockPos(x, ground, z)).getBlock().getName().getString(),
                        level.getBrightness(net.minecraft.world.level.LightLayer.SKY, new BlockPos(x, ground + 1, z))));
            }
        } else {
            lines.add("(Stand on the Nether and run this again to check the ground there too: /execute in minecraft:the_nether run planet tp 0 0)");
        }
    }

    /** Top of the terrain (lava counts, fungi, stems, wart, roots and vines don't). */
    private static int groundY(ServerLevel level, int x, int z) {
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos(x, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1, z);
        while (q.getY() > level.getMinBuildHeight()) {
            BlockState st = level.getBlockState(q);
            boolean plant = st.isAir() || st.is(BlockTags.LOGS) || st.is(BlockTags.WART_BLOCKS) || st.is(Blocks.SHROOMLIGHT)
                    || st.canBeReplaced() || st.is(Blocks.WEEPING_VINES) || st.is(Blocks.TWISTING_VINES) || st.is(Blocks.WEEPING_VINES_PLANT)
                    || st.is(Blocks.TWISTING_VINES_PLANT) || st.is(Blocks.FIRE) || st.is(Blocks.SOUL_FIRE);
            if (st.getFluidState().is(Fluids.LAVA) || !plant) return q.getY();
            q.move(0, -1, 0);
        }
        return q.getY();
    }

    /**
     * Builds an obsidian frame (4 wide, 5 high) in empty air high above the player (or the
     * Overworld's spawn), lights its inside, checks no portal formed, and puts the air back.
     */
    private static void portals(CommandSourceStack src, List<String> lines, List<String> problems) {
        if (NetherRules.PORTALS) problems.add("nether portals are switched on");
        ServerPlayer p = src.getPlayer();
        ServerLevel level = p != null && (p.level().dimension().equals(Level.OVERWORLD) || p.level().dimension().equals(Level.NETHER))
                ? p.serverLevel() : src.getServer().overworld();
        BlockPos base = p != null && p.serverLevel() == level ? p.blockPosition() : level.getSharedSpawnPos();
        int y0 = level.getMaxBuildHeight() - 12;
        BlockPos o = new BlockPos(base.getX() + 3, y0, base.getZ() + 3);
        if (!level.hasChunkAt(o)) { lines.add("Portals: off (the test frame's place isn't loaded, so it wasn't lit)"); return; }
        for (int dx = 0; dx < 4; dx++) for (int dy = 0; dy < 5; dy++)
            if (!level.getBlockState(o.offset(dx, dy, 0)).isAir()) { lines.add("Portals: off (no empty space for the test frame; not lit)"); return; }
        List<BlockPos> placed = new ArrayList<>();
        try {
            for (int dx = 0; dx < 4; dx++) for (int dy = 0; dy < 5; dy++) {
                boolean edge = dx == 0 || dx == 3 || dy == 0 || dy == 4;
                if (!edge) continue;
                BlockPos q = o.offset(dx, dy, 0);
                level.setBlock(q, Blocks.OBSIDIAN.defaultBlockState(), 3);
                placed.add(q);
            }
            BlockPos fire = o.offset(1, 1, 0);
            placed.add(fire);
            level.setBlock(fire, BaseFireBlock.getState(level, fire), 11);
            int portal = 0;
            for (int dx = 1; dx <= 2; dx++) for (int dy = 1; dy <= 3; dy++)
                if (level.getBlockState(o.offset(dx, dy, 0)).is(Blocks.NETHER_PORTAL)) portal++;
            if (portal > 0) problems.add("lighting an obsidian frame made a nether portal (" + portal + " portal blocks)");
            else lines.add("Portals: off (a lit obsidian frame stayed a frame)");
        } finally {
            for (int dx = 0; dx < 4; dx++) for (int dy = 0; dy < 5; dy++) level.setBlock(o.offset(dx, dy, 0), Blocks.AIR.defaultBlockState(), 3);
        }
    }
}
