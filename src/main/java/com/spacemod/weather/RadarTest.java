package com.spacemod.weather;

import com.mojang.brigadier.context.CommandContext;
import com.simibubi.create.api.stress.BlockStressValues;
import com.spacemod.content.SpaceBlocks;
import com.spacemod.content.WeatherRadarBlockEntity;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.entity.ComparatorBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * /spacemod test radar: builds a Weather Radar on a Create creative motor (16 RPM) 3 blocks east
 * of you, with a comparator reading it, and checks:
 *  1. it turns (speed, not over-stressed) and has a stress impact registered;
 *  2. under a storm forced over it the signal is 12-15 and the comparator gives the same;
 *  3. with the motor gone it stops, and still reads the storm (rotation only spins the dish);
 *  4. with the motor back and clear sky forced instead, it turns again and the signal is 0.
 * Everything placed is put back afterwards, and the forced weather removed.
 */
public final class RadarTest {
    private RadarTest() {}

    private static final class Run {
        CommandSourceStack src;
        Weather w;
        ServerLevel level;
        BlockPos motor, radar, comparator, support;
        final Map<BlockPos, BlockState> old = new LinkedHashMap<>();
        int stage, ticks, waitSteps = -1, stormId = -1, clearId = -1;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("radar").executes(RadarTest::start))));
    }

    private static BlockState motorState() {
        Block b = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("create", "creative_motor"));
        return b == Blocks.AIR ? null : b.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP);
    }

    private static int start(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (run != null) { src.sendFailure(Component.literal("A radar test is already running.")); return 0; }
        Weather w = Weather.of(p.level());
        if (w == null) { src.sendFailure(Component.literal("No running weather here (not a planet with air, or still starting).")); return 0; }
        if (motorState() == null) { src.sendFailure(Component.literal("Create's creative motor isn't there.")); return 0; }
        Run r = new Run();
        r.src = src; r.w = w; r.level = p.serverLevel();
        // the first spot 3 east of you with 2 free blocks above something solid-ish
        BlockPos base = p.blockPosition().east(3);
        for (int dy = 0; dy < 8; dy++) {
            BlockPos m = base.above(dy);
            if (r.level.getBlockState(m).canBeReplaced() && r.level.getBlockState(m.above()).canBeReplaced()
                    && r.level.getBlockState(m.east()).canBeReplaced() && r.level.getBlockState(m.above().east()).canBeReplaced()) { base = m; break; }
        }
        r.motor = base;
        r.radar = base.above();
        r.support = base.east();
        r.comparator = r.radar.east();
        for (BlockPos q : List.of(r.motor, r.radar, r.support, r.comparator)) r.old.put(q, r.level.getBlockState(q));
        r.level.setBlockAndUpdate(r.support, Blocks.STONE.defaultBlockState());
        r.level.setBlockAndUpdate(r.radar, SpaceBlocks.WEATHER_RADAR.get().defaultBlockState());
        r.level.setBlockAndUpdate(r.motor, motorState());
        r.level.setBlockAndUpdate(r.comparator, Blocks.COMPARATOR.defaultBlockState().setValue(ComparatorBlock.FACING, Direction.WEST));
        say(src, String.format("Radar test: a Weather Radar at %d %d %d on a creative motor, with a comparator east of it.",
                r.radar.getX(), r.radar.getY(), r.radar.getZ()));
        run = r;
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        r.ticks++;
        if (r.ticks > 2400) { r.problems.add("the test took over 2 minutes (weather frozen? /spacemod weather resume)"); finish(r); return; }
        WeatherRadarBlockEntity be = r.level.getBlockEntity(r.radar) instanceof WeatherRadarBlockEntity x ? x : null;
        if (be == null) { r.problems.add("the radar's block entity is gone"); finish(r); return; }
        // waiting for a weather step after a forcing, then 30 ticks for the signal (updated once a second) and comparator
        if (r.waitSteps >= 0) {
            if (r.w.stepsDone <= r.waitSteps) return;
            r.waitSteps = -1;
            r.ticks = 0;
            return;
        }
        double[] xz = WeatherRadarBlockEntity.worldXZ(r.level, r.radar);
        switch (r.stage) {
            case 0 -> { // turning
                if (r.ticks < 40) return;
                double impact = BlockStressValues.getImpact(SpaceBlocks.WEATHER_RADAR.get());
                say(r.src, String.format("  1. turning at %.0f RPM, over-stressed: %s, stress impact %.1f per RPM", be.getSpeed(), be.isOverStressed(), impact));
                if (be.getSpeed() == 0) r.problems.add("the radar doesn't turn on the creative motor");
                if (be.isOverStressed()) r.problems.add("the radar is over-stressed on a creative motor");
                if (impact <= 0) r.problems.add("no stress impact registered for the radar");
                r.stormId = r.w.force("storm", xz[0], xz[1], WeatherConfig.FORCED_RADIUS.get(), 3.0);
                r.waitSteps = r.w.stepsDone;
                r.stage = 1;
            }
            case 1 -> { // storm
                if (r.ticks < 30) return;
                int sig = be.signal(), cmp = comparator(r);
                WeatherLocal l = be.here();
                say(r.src, String.format("  2. storm forced: weather at the radar %s; signal %d, comparator %d", describe(l), sig, cmp));
                if (sig < 12) r.problems.add("signal " + sig + " under a storm (expected 12-15)");
                if (cmp != sig) r.problems.add("the comparator gives " + cmp + ", the radar " + sig);
                r.level.setBlockAndUpdate(r.motor, Blocks.AIR.defaultBlockState());
                r.ticks = 0;
                r.stage = 2;
            }
            case 2 -> { // no rotation
                if (r.ticks < 40) return;
                int sig = be.signal(), cmp = comparator(r);
                say(r.src, String.format("  3. motor removed: turning at %.0f RPM; signal %d, comparator %d (storm still over it)", be.getSpeed(), sig, cmp));
                if (be.getSpeed() != 0) r.problems.add("the radar still turns without its motor");
                if (sig < 12 || cmp != sig) r.problems.add("signal " + sig + " / comparator " + cmp + " without rotation (expected the storm's 12-15 still)");
                r.level.setBlockAndUpdate(r.motor, motorState());
                int stormId = r.stormId;
                r.w.forced.removeIf(f -> f.id == stormId);
                r.clearId = r.w.force("clear", xz[0], xz[1], WeatherConfig.FORCED_RADIUS.get(), 3.0);
                r.waitSteps = r.w.stepsDone;
                r.stage = 3;
            }
            case 3 -> { // clear, turning again
                if (r.ticks < 40) return;
                int sig = be.signal(), cmp = comparator(r);
                say(r.src, String.format("  4. motor back, clear sky forced: turning at %.0f RPM; weather at the radar %s; signal %d, comparator %d",
                        be.getSpeed(), describe(be.here()), sig, cmp));
                if (be.getSpeed() == 0) r.problems.add("the radar doesn't turn again with its motor back");
                if (sig != 0 || cmp != 0) r.problems.add("signal " + sig + " / comparator " + cmp + " under clear sky (expected 0)");
                finish(r);
            }
            default -> finish(r);
        }
    }

    private static int comparator(Run r) {
        return r.level.getBlockEntity(r.comparator) instanceof ComparatorBlockEntity c ? c.getOutputSignal() : -1;
    }

    private static String describe(WeatherLocal l) {
        if (l == null) return "none";
        return String.format("%s (rain %.0f%%, thunder %.0f%%)", l.storm() ? "storm" : l.wet() ? (l.snow() ? "snow" : "rain") : "dry", l.rain() * 100, l.thunder() * 100);
    }

    private static void finish(Run r) {
        run = null;
        int a = r.stormId, b = r.clearId;
        r.w.forced.removeIf(f -> f.id == a || f.id == b);
        r.w.manualSteps = Math.max(r.w.manualSteps, 1);
        // put back what was there: the comparator first (it needs its support), the motor before the radar
        for (BlockPos q : List.of(r.comparator, r.motor, r.radar, r.support)) r.level.setBlockAndUpdate(q, r.old.get(q));
        if (r.problems.isEmpty()) say(r.src, "Radar test PASSED. (Open the radar by hand to see its scope; it was removed again.)");
        else {
            say(r.src, "Radar test: " + r.problems.size() + " problem(s):");
            for (String s : r.problems) say(r.src, "  - " + s);
        }
    }

    private static void say(CommandSourceStack src, String s) {
        WeatherCommand.say(src, s);
    }
}
