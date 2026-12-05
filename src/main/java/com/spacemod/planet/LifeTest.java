package com.spacemod.planet;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.planet.Atlas.Side;
import com.spacemod.planet.CubeSphere.Face;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FarmBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * /spacemod test life [seconds]: do crops grow and mobs spawn properly on a round planet, also
 * just across a cube edge from you (Nov 26 rewrote both to go by distance along the planet:
 * ChunkMapSpawnMixin; never confirmed in game).
 *
 *  - Crops: four wheat plants round a water block at two sites: next to you, and on the real face
 *    across the nearest edge, about 12 blocks past it (stand within 64 blocks of an edge). Random
 *    ticks are sped up (randomTickSpeed 300) for the test and put back after. The site across the
 *    edge must grow at least 40% as much as the one next to you, and both must grow at all.
 *  - Spawns: every natural spawn in this dimension during the test: kind, face, distance from you
 *    along the planet. A spawn in the unused filler beside an edge, or further than 128 blocks
 *    along the planet from every player, is a problem.
 *  - Filler: mobs sitting deep in the unused area beside edges (they should be moved or gone).
 *
 * The plants and water are removed at the end.
 */
public final class LifeTest {
    private LifeTest() {}

    private record Site(String name, BlockPos water, List<BlockPos> crops, Face face, double along) {}

    private static final class Run {
        CommandSourceStack src;
        ServerPlayer player;
        ServerLevel level;
        Atlas atlas;
        List<Site> sites = new ArrayList<>();
        int oldSpeed;
        long end;
        final Map<String, Integer> spawnsByFace = new TreeMap<>();
        final Map<String, Integer> spawnsByKind = new TreeMap<>();
        final List<String> problems = new ArrayList<>();
        int spawns;
        double farthest;
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("sun").executes(LifeTest::sun))
                .then(Commands.literal("clock").executes(LifeTest::clock))
                .then(Commands.literal("life").executes(c -> start(c, 30))
                        .then(Commands.argument("seconds", IntegerArgumentType.integer(10, 600)).executes(c -> start(c, IntegerArgumentType.getInteger(c, "seconds")))))));
    }

    // ------------------------------------------------------------------ sun

    private record SunRun(CommandSourceStack src, net.minecraft.world.entity.monster.Zombie zombie, boolean expect, long end) {}

    private static SunRun sunRun;

    /**
     * /spacemod test sun: the local Sun where you stand against vanilla's world clock, and a zombie
     * under open sky 6 blocks away for 10 s: it must burn if the local Sun is up and not if it's down
     * (MobSunburnMixin), whatever vanilla's clock says.
     */
    private static int sun(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (sunRun != null) { src.sendFailure(Component.literal("A sun test is already running.")); return 0; }
        ServerLevel level = p.serverLevel();
        double s = LocalSun.elevationSin(level, p.getX(), p.getZ());
        if (Double.isNaN(s)) { src.sendFailure(Component.literal("Stand on a round planet first.")); return 0; }
        boolean up = s > 0.05;
        int bx = (int) Math.floor(p.getX() + 6), bz = (int) Math.floor(p.getZ());
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
        var z = net.minecraft.world.entity.EntityType.ZOMBIE.create(level);
        if (z == null) return 0;
        z.moveTo(bx + 0.5, y, bz + 0.5, 0, 0);
        z.setPersistenceRequired();
        z.setNoAi(true); // stays in the open
        level.addFreshEntity(z);
        sunRun = new SunRun(src, z, up, level.getServer().getTickCount() + 200);
        src.sendSystemMessage(Component.literal(String.format("Sun test: the Sun is %.0f deg %s your horizon here; vanilla's world clock says %s. A zombie in the open 6 blocks east: it %s burn in the next 10 s.",
                Math.abs(Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, s))))), s >= 0 ? "above" : "below", level.isDay() ? "day" : "night", up ? "should" : "should not")));
        return 1;
    }

    private static void sunTick(MinecraftServer server) {
        SunRun r = sunRun;
        if (r == null) return;
        boolean burning = r.zombie().isOnFire() || r.zombie().isRemoved();
        if (burning != r.expect() && server.getTickCount() < r.end() && !burning) return; // wait for the fire
        if (!burning && server.getTickCount() < r.end()) return;
        sunRun = null;
        boolean pass = burning == r.expect();
        String msg = String.format("Sun test %s: the zombie %s (expected %s).", pass ? "PASSED" : "FAILED", burning ? "caught fire" : "did not burn", r.expect() ? "to burn" : "not to burn");
        r.src().sendSystemMessage(Component.literal(msg));
        SpaceMod.LOGGER.info("[life test] {}", msg);
        if (!r.zombie().isRemoved()) r.zombie().discard();
    }

    // ------------------------------------------------------------------ clock

    private record ClockRun(CommandSourceStack src, net.minecraft.world.entity.npc.Villager villager, long end, List<String> problems) {}

    private static ClockRun clockRun;

    /**
     * /spacemod test clock: day and night where you stand against vanilla's world clock, and checks
     * that the server follows the local one: the light level in the open (monster spawning, spiders),
     * whether a bed works now, whether phantoms could come, and (after 3 s) what a villager next to
     * you is doing against its schedule at the local time.
     */
    private static int clock(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (clockRun != null) { src.sendFailure(Component.literal("A clock test is already running.")); return 0; }
        ServerLevel level = p.serverLevel();
        double s = LocalSun.elevationSin(level, p.getX(), p.getZ());
        if (Double.isNaN(s)) { src.sendFailure(Component.literal("Stand on a round planet first.")); return 0; }
        List<String> problems = new ArrayList<>();
        long local = LocalSun.dayTime(level, p.getX(), p.getZ()) % 24000L;
        int darken = LocalSun.skyDarken(level, p.getX(), p.getZ());
        boolean day = LocalSun.isDayAt(level, p.getX(), p.getZ());
        say(src, String.format("Clock test: Sun %.0f deg %s the horizon here; local time %s (%d), sky darkening %d. Vanilla's world clock: %s (%d), darkening %d.",
                Math.abs(Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, s))))), s >= 0 ? "above" : "below", hhmm(local), local, darken,
                level.isDay() ? "day" : "night", level.getDayTime() % 24000L, level.getSkyDarken()));
        // light in the open above the ground here; monsters may spawn at light 7 or less (vanilla's
        // overworld test is light <= a random 0..7), so outdoors at night (4) they can
        int bx = p.getBlockX(), bz = p.getBlockZ();
        BlockPos open = new BlockPos(bx, level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz) + 1, bz);
        int sky = level.getBrightness(net.minecraft.world.level.LightLayer.SKY, open), block = level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, open);
        int got = level.getMaxLocalRawBrightness(open), want = Math.max(sky - darken, block);
        say(src, String.format("  light in the open here: %d (sky %d minus local darkening %d; vanilla's clock would give %d): monsters %s spawn in the open here now",
                got, sky, darken, Math.max(sky - level.getSkyDarken(), block), got <= 7 ? "can" : "can't"));
        if (got != want) problems.add(String.format("light level %d, but the local Sun gives %d", got, want));
        say(src, "  beds: " + (day ? "not now (the Sun is up here)" : "you can sleep now") + "; phantoms " + (darken >= 5 ? "can" : "can't") + " come here now");
        // a villager for 3 s
        var v = net.minecraft.world.entity.EntityType.VILLAGER.create(level);
        if (v != null) {
            v.moveTo(p.getX() + 3, p.getY(), p.getZ(), 0, 0);
            level.addFreshEntity(v);
        }
        clockRun = new ClockRun(src, v, level.getServer().getTickCount() + 60, problems);
        return 1;
    }

    private static void clockTick(MinecraftServer server) {
        ClockRun r = clockRun;
        if (r == null || server.getTickCount() < r.end()) return;
        clockRun = null;
        var v = r.villager();
        if (v != null && !v.isRemoved()) {
            long local = LocalSun.dayTime(v.level(), v.getX(), v.getZ()) % 24000L;
            var want = v.getBrain().getSchedule().getActivityAt((int) local);
            var now = v.getBrain().getActiveNonCoreActivity().orElse(null);
            say(r.src(), String.format("  villager: local time %s, its schedule says %s, it is doing %s", hhmm(local), want, now));
            // a new villager has no job or meeting bell, so "work" and "meet" can't start: what tells
            // day from night is resting, which must match the schedule at the local time
            boolean wantRest = want == net.minecraft.world.entity.schedule.Activity.REST;
            boolean resting = now == net.minecraft.world.entity.schedule.Activity.REST;
            if (wantRest != resting && now != net.minecraft.world.entity.schedule.Activity.PANIC)
                r.problems().add("the villager is " + (resting ? "resting" : "not resting") + " but its schedule at the local time says " + want);
            v.discard();
        }
        if (r.problems().isEmpty()) say(r.src(), "Clock test PASSED.");
        else {
            say(r.src(), "Clock test: " + r.problems().size() + " problem(s):");
            for (String p : r.problems()) say(r.src(), "  - " + p);
        }
    }

    /** Vanilla day ticks as a clock time (0 = 06:00). */
    private static String hhmm(long ticks) {
        long minutes = Math.floorMod(ticks * 60 / 1000 + 6 * 60, 24 * 60);
        return String.format("%02d:%02d", minutes / 60, minutes % 60);
    }

    private static void say(CommandSourceStack src, String s) {
        src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[clock test] {}", s);
    }

    private static int start(CommandContext<CommandSourceStack> c, int seconds) {
        CommandSourceStack src = c.getSource();
        if (run != null) { src.sendFailure(Component.literal("A life test is already running.")); return 0; }
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        ServerLevel level = p.serverLevel();
        Planet planet = Planets.round(level.dimension());
        if (planet == null) { src.sendFailure(Component.literal("Stand on a round planet first.")); return 0; }
        Atlas atlas = Atlas.of(planet.circumference());
        Face home = Frames.guessHome(atlas, p.getX(), p.getZ());
        double hx = atlas.toHomeX(home, p.getX()), hz = p.getZ();

        // the nearest side of this face, and how far
        Side near = null;
        double best = Double.MAX_VALUE;
        for (Side s : Side.values()) {
            double d = switch (s) {
                case EAST -> atlas.x0(home) + atlas.size() - hx;
                case WEST -> hx - atlas.x0(home);
                case NORTH -> hz - atlas.z0(home);
                case SOUTH -> atlas.z0(home) + atlas.size() - hz;
            };
            if (d < best) { best = d; near = s; }
        }
        Run r = new Run();
        r.src = src;
        r.player = p;
        r.level = level;
        r.atlas = atlas;

        // control site: 6 blocks inwards from you
        double ix = hx - near.dx * 6, iz = hz - near.dz * 6;
        Site here = build(level, atlas, "next to you", ix, iz, home, 6);
        if (here != null) r.sites.add(here);
        // across the nearest edge
        if (best <= 64) {
            double past = best + 12;
            double ax = hx + near.dx * past, az = hz + near.dz * past;
            Frames.Real real = Frames.resolveFrom(atlas, home, ax, az);
            double rx = real.map().x(ax, az), rz = real.map().z(ax, az);
            boolean turned = atlas.edge(home, near).map().r != 0;
            Site across = build(level, atlas, "across the " + near.name().toLowerCase() + " edge (on " + real.face() + ", "
                    + (turned ? "a turned edge" : "a straight join: try a turned edge too") + ")", rx, rz, real.face(), past);
            if (across != null) r.sites.add(across);
        } else {
            say(r, String.format("The nearest edge of face %s is %.0f blocks %s: stand within 64 blocks of an edge for the across-the-edge check.",
                    home, best, near.name().toLowerCase()));
        }
        if (r.sites.isEmpty()) { src.sendFailure(Component.literal("Couldn't find ground for the test plants.")); return 0; }

        GameRules.IntegerValue speed = level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING);
        r.oldSpeed = speed.get();
        speed.set(300, level.getServer());
        r.end = level.getServer().getTickCount() + seconds * 20L;
        run = r;
        StringBuilder where = new StringBuilder();
        for (Site s : r.sites) where.append(String.format(" %s: %d %d %d (%.0f blocks along the planet);", s.name, s.water.getX(), s.water.getY(), s.water.getZ(), s.along));
        say(r, String.format("Life test, %d s: you're on face %s, %.0f blocks from its %s edge. Crops planted:%s random ticks sped up. Counting natural spawns.",
                seconds, home, best, near.name().toLowerCase(), where));
        return 1;
    }

    /** Water at the surface at (x, z) with farmland and young wheat on its four sides. */
    private static Site build(ServerLevel level, Atlas atlas, String name, double x, double z, Face face, double along) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        level.getChunk(bx >> 4, bz >> 4);
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz) - 1;
        if (y <= level.getMinBuildHeight()) return null;
        BlockPos water = new BlockPos(bx, y, bz);
        level.setBlock(water, Blocks.WATER.defaultBlockState(), 3);
        List<BlockPos> crops = new ArrayList<>();
        BlockState farm = Blocks.FARMLAND.defaultBlockState().setValue(FarmBlock.MOISTURE, 7);
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            BlockPos f = water.offset(d[0], 0, d[1]);
            level.setBlock(f, farm, 3);
            level.setBlock(f.above(2), Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(f.above(), Blocks.WHEAT.defaultBlockState(), 3);
            crops.add(f.above());
        }
        level.setBlock(water.above(), Blocks.AIR.defaultBlockState(), 3);
        return new Site(name, water, crops, face, along);
    }

    private static int growth(ServerLevel level, Site s) {
        int sum = 0;
        for (BlockPos c : s.crops) {
            BlockState st = level.getBlockState(c);
            if (st.getBlock() instanceof CropBlock crop) sum += crop.getAge(st);
        }
        return sum;
    }

    /** Natural spawns during a test: where, what, and how far from the nearest player along the planet. */
    @SubscribeEvent
    public static void onSpawn(FinalizeSpawnEvent event) {
        Run r = run;
        if (r == null || event.getSpawnType() != MobSpawnType.NATURAL || event.getLevel().getLevel() != r.level) return;
        Mob m = event.getEntity();
        double x = event.getX(), z = event.getZ();
        double xc = r.atlas.toCanonicalX(x);
        Face f = r.atlas.sphere().faceAt(xc, z);
        String face = f == null ? "FILLER" : f.name();
        double nearest = Double.MAX_VALUE;
        for (ServerPlayer p : r.level.players()) {
            m.setPos(x, event.getY(), z); // distanceTo goes along the planet (EntityDistanceMixin)
            nearest = Math.min(nearest, p.distanceTo(m));
        }
        r.spawns++;
        r.spawnsByFace.merge(face, 1, Integer::sum);
        r.spawnsByKind.merge(m.getType().toShortString(), 1, Integer::sum);
        r.farthest = Math.max(r.farthest, nearest);
        if (f == null) {
            double[] depth = new double[1];
            Frames.toReal(r.atlas, x, z, depth);
            if (depth[0] > 16) r.problems.add(String.format("%s spawned %.0f blocks into the filler beside an edge at %.0f %.0f", m.getType().toShortString(), depth[0], x, z));
        }
        if (nearest > 128 + 8) r.problems.add(String.format("%s spawned %.0f blocks (along the planet) from the nearest player", m.getType().toShortString(), nearest));
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        sunTick(event.getServer());
        clockTick(event.getServer());
        Run r = run;
        if (r == null || event.getServer().getTickCount() < r.end) return;
        run = null;
        MinecraftServer server = event.getServer();
        r.level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(r.oldSpeed, server);
        try {
            report(r);
        } finally {
            for (Site s : r.sites) {
                for (BlockPos c : s.crops) {
                    r.level.setBlock(c, Blocks.AIR.defaultBlockState(), 3);
                    r.level.setBlock(c.below(), Blocks.DIRT.defaultBlockState(), 3);
                }
                r.level.setBlock(s.water, Blocks.DIRT.defaultBlockState(), 3);
            }
        }
    }

    private static void report(Run r) {
        int control = -1;
        for (Site s : r.sites) {
            int g = growth(r.level, s);
            boolean ticking = r.level.shouldTickBlocksAt(s.water);
            say(r, String.format("  crops %s: grew %d stage(s) in total (of 28), chunk %s", s.name, g, ticking ? "ticking" : "NOT TICKING"));
            if (control < 0) {
                control = g;
                if (g == 0) r.problems.add("the crops next to you didn't grow at all (is it a planet with air?)");
            } else if (control > 0 && g < control * 0.4) {
                r.problems.add(String.format("crops %s grew %d against %d next to you: random ticks are missing over the edge", s.name, g, control));
            }
        }
        say(r, String.format("  natural spawns: %d %s, by face %s, farthest %.0f blocks along the planet from a player",
                r.spawns, r.spawnsByKind, r.spawnsByFace, r.farthest));
        if (r.spawns == 0) say(r, "  (no natural spawns in this time: by day few monsters spawn on the surface; try at night or with a longer test)");
        int stuck = 0;
        for (Entity e : r.level.getAllEntities()) {
            if (!(e instanceof Mob m)) continue;
            double[] depth = new double[1];
            if (r.atlas.sphere().faceAt(r.atlas.toCanonicalX(e.getX()), e.getZ()) != null) continue;
            Frames.toReal(r.atlas, e.getX(), e.getZ(), depth);
            if (depth[0] <= 16) continue;
            stuck++;
            double nearest = Double.MAX_VALUE;
            for (ServerPlayer p : r.level.players()) nearest = Math.min(nearest, p.distanceTo(e));
            // what it is, where, how deep, how old, how far from a player, and how it came (spawn reason if known)
            String line = String.format("%s at %.0f %.0f %.0f, %.0f blocks into the filler (nearest face %s), %d s old, %s, %s%s",
                    m.getType().toShortString(), e.getX(), e.getY(), e.getZ(), depth[0], r.atlas.sphere().nearestFace(r.atlas.toCanonicalX(e.getX()), e.getZ()),
                    e.tickCount / 20, nearest < 1e6 ? String.format("%.0f blocks from a player along the planet", nearest) : "no player",
                    m.isPersistenceRequired() ? "persistent" : "may despawn", m.isNoAi() ? ", no AI" : "");
            say(r, "  in the filler: " + line);
        }
        if (stuck > 0) r.problems.add(stuck + " mob(s) are deep in the unused filler beside edges (listed above)");
        if (r.problems.isEmpty()) say(r, "Life test PASSED.");
        else {
            say(r, "Life test: " + r.problems.size() + " problem(s):");
            for (String p : r.problems.subList(0, Math.min(8, r.problems.size()))) say(r, "  - " + p);
        }
    }

    private static void say(Run r, String s) {
        r.src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[life test] {}", s);
    }
}
