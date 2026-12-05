package com.spacemod.planet;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.space.TestBots;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.PhantomSpawner;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Night tests under the local Sun (Nov 29), both run in one go where you stand:
 *
 *  /spacemod test bed: a bed 4 blocks east and a simulated survival player beside it, who tries to
 *  sleep with no monster around and then with a still zombie 4 blocks away. Under the local night
 *  the first must sleep and the second must get "monsters nearby"; under the local day both must
 *  get "you can only sleep at night". Everything is removed after.
 *
 *  /spacemod test phantom [tries]: your time since rest is set to about 100 days, the game's own
 *  phantom spawner is run [tries] times (default 20), and the phantoms near you are counted, then
 *  removed and your time since rest put back. Under the local night (darkening 5 or more), open to
 *  the sky, at least one must come; under the local day none may.
 */
public final class NightTest {
    private NightTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("bed").executes(NightTest::bed))
                .then(Commands.literal("phantom").executes(c -> phantom(c, 20))
                        .then(Commands.argument("tries", IntegerArgumentType.integer(1, 200))
                                .executes(c -> phantom(c, IntegerArgumentType.getInteger(c, "tries")))))));
    }

    // ------------------------------------------------------------------ bed

    private static int bed(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        ServerLevel level = p.serverLevel();
        Boolean dayB = LocalSun.isDayAt(level, p.getX(), p.getZ());
        if (dayB == null) { src.sendFailure(Component.literal("Stand on a round planet first.")); return 0; }
        boolean day = dayB;
        List<String> problems = new ArrayList<>();
        say(src, "bed", String.format("Bed test: local %s here (sky darkening %d); vanilla's world clock says %s.",
                day ? "day" : "night", LocalSun.skyDarken(level, p.getX(), p.getZ()), level.isDay() ? "day" : "night"));
        if (p.isCreative()) say(src, "bed", "  note: you are in creative, and in creative monsters never stop you sleeping (as in vanilla). The test uses a survival player.");

        // a bed facing east, 4 blocks east of you, on a stone floor with air above
        int x = p.getBlockX() + 4, z = p.getBlockZ();
        int y = Math.max(level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z), level.getHeight(Heightmap.Types.MOTION_BLOCKING, x + 1, z));
        BlockPos foot = new BlockPos(x, y, z), head = foot.east();
        Map<BlockPos, BlockState> saved = new LinkedHashMap<>();
        for (BlockPos b : List.of(foot, head)) {
            for (int dy = -1; dy <= 2; dy++) saved.put(b.above(dy), level.getBlockState(b.above(dy)));
        }
        for (BlockPos b : List.of(foot, head)) {
            level.setBlock(b.below(), Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(b.above(), Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(b.above(2), Blocks.AIR.defaultBlockState(), 3);
        }
        BlockState bed = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.EAST);
        level.setBlock(foot, bed.setValue(BedBlock.PART, BedPart.FOOT), 3);
        level.setBlock(head, bed.setValue(BedBlock.PART, BedPart.HEAD), 3);

        ServerPlayer bot = TestBots.spawn(level, "BedBot", new Vec3(x + 0.5, y, z - 1 + 0.5), false);
        Zombie zombie = null;
        try {
            if (bot == null) { problems.add("could not make the test player"); return report(src, "bed", problems); }
            bot.setGameMode(GameType.SURVIVAL);
            // 1. no monster around
            String r1 = trySleep(bot, head);
            String want1 = day ? "NOT_POSSIBLE_NOW" : "slept";
            say(src, "bed", "  no monster near: " + nice(r1) + (r1.equals(want1) ? "" : "  <-- expected " + nice(want1)));
            if (!r1.equals(want1)) problems.add("with no monster near: " + nice(r1) + ", expected " + nice(want1));
            // 2. a still zombie 4 blocks from the bed
            zombie = EntityType.ZOMBIE.create(level);
            if (zombie != null) {
                zombie.moveTo(x + 0.5, y, z + 4.5, 0, 0);
                zombie.setNoAi(true);
                zombie.setPersistenceRequired();
                level.addFreshEntity(zombie);
                String r2 = trySleep(bot, head);
                String want2 = day ? "NOT_POSSIBLE_NOW" : "NOT_SAFE";
                say(src, "bed", "  zombie 4 blocks away: " + nice(r2) + (r2.equals(want2) ? "" : "  <-- expected " + nice(want2)));
                if (!r2.equals(want2)) problems.add("with a zombie 4 blocks away: " + nice(r2) + ", expected " + nice(want2));
            }
        } finally {
            if (zombie != null) zombie.discard();
            if (bot != null) TestBots.remove(bot);
            // bed first (removing a half drops the other), then the rest
            level.setBlock(head, Blocks.AIR.defaultBlockState(), 2 | 16);
            level.setBlock(foot, Blocks.AIR.defaultBlockState(), 2 | 16);
            saved.forEach((b, s) -> level.setBlock(b, s, 3));
            level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(foot).inflate(3), e -> e.getItem().is(net.minecraft.world.item.Items.RED_BED)).forEach(e -> e.discard());
        }
        return report(src, "bed", problems);
    }

    /** "slept", or the problem's name; the player is woken straight away. */
    private static String trySleep(ServerPlayer bot, BlockPos head) {
        var result = bot.startSleepInBed(head);
        if (result.left().isPresent()) return result.left().get().name();
        bot.stopSleepInBed(true, true);
        return "slept";
    }

    private static String nice(String r) {
        return switch (r) {
            case "slept" -> "slept";
            case "NOT_POSSIBLE_NOW" -> "\"you can only sleep at night\"";
            case "NOT_SAFE" -> "\"monsters nearby\"";
            case "NOT_POSSIBLE_HERE" -> "\"can't sleep in this dimension\"";
            case "TOO_FAR_AWAY" -> "\"bed too far away\"";
            case "OBSTRUCTED" -> "\"bed obstructed\"";
            default -> r;
        };
    }

    // ------------------------------------------------------------------ phantom

    private static int phantom(CommandContext<CommandSourceStack> c, int tries) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        ServerLevel level = p.serverLevel();
        if (Planets.round(level.dimension()) == null || LocalSun.isDayAt(level, p.getX(), p.getZ()) == null) {
            src.sendFailure(Component.literal("Stand on a round planet first.")); return 0;
        }
        List<String> problems = new ArrayList<>();
        int darken = LocalSun.skyDarken(level, p.getX(), p.getZ());
        BlockPos at = p.blockPosition();
        boolean sky = level.canSeeSky(at), aboveSea = at.getY() >= level.getSeaLevel();
        boolean shouldCome = darken >= 5 && sky && aboveSea;
        say(src, "phantom", String.format("Phantom test: local sky darkening %d here (%s); vanilla's world clock says %s. Open to the sky: %s, at or above sea level: %s. Phantoms %s come.",
                darken, darken >= 5 ? "dark enough" : "too light", level.isDay() ? "day" : "night", sky ? "yes" : "no", aboveSea ? "yes" : "no",
                shouldCome ? "should" : "should not"));
        if (!level.getGameRules().getBoolean(GameRules.RULE_DOINSOMNIA)) problems.add("the doInsomnia game rule is off");
        if (level.getDifficulty() == Difficulty.PEACEFUL) problems.add("the difficulty is peaceful (no phantoms at all)");
        if (!problems.isEmpty()) return report(src, "phantom", problems);

        var stat = Stats.CUSTOM.get(Stats.TIME_SINCE_REST);
        int before = p.getStats().getValue(stat);
        AABB box = new AABB(at).inflate(48, 64, 48);
        Set<Integer> old = new HashSet<>();
        for (Phantom ph : level.getEntitiesOfClass(Phantom.class, box)) old.add(ph.getId());
        List<Phantom> spawned = new ArrayList<>();
        try {
            for (int i = 0; i < tries; i++) {
                p.getStats().setValue(p, stat, 2_000_000); // about 100 days without sleep
                new PhantomSpawner().tick(level, true, false); // a new spawner is due at once
            }
            for (Phantom ph : level.getEntitiesOfClass(Phantom.class, box)) if (!old.contains(ph.getId())) spawned.add(ph);
        } finally {
            p.getStats().setValue(p, stat, before);
        }
        say(src, "phantom", String.format("  %d spawner runs: %d phantom(s) came%s", tries, spawned.size(),
                spawned.isEmpty() ? "" : String.format(" (the first %.0f blocks above you)", spawned.get(0).getY() - p.getY())));
        spawned.forEach(Phantom::discard);
        if (shouldCome && spawned.isEmpty()) problems.add("no phantom came in " + tries + " runs under the local night");
        if (!shouldCome && !spawned.isEmpty()) problems.add(spawned.size() + " phantom(s) came where they shouldn't");
        return report(src, "phantom", problems);
    }

    // ------------------------------------------------------------------

    private static int report(CommandSourceStack src, String what, List<String> problems) {
        String name = Character.toUpperCase(what.charAt(0)) + what.substring(1);
        if (problems.isEmpty()) say(src, what, name + " test PASSED.");
        else {
            say(src, what, name + " test: " + problems.size() + " problem(s):");
            for (String s : problems) say(src, what, "  - " + s);
        }
        return problems.isEmpty() ? 1 : 0;
    }

    private static void say(CommandSourceStack src, String what, String s) {
        src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[{} test] {}", what, s);
    }
}
