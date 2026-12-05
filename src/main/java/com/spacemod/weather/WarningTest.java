package com.spacemod.weather;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.content.SpaceBlocks;
import com.spacemod.content.WeatherRadarBlockEntity;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * /spacemod test weather warnings (W5):
 * <ol>
 * <li>-4. WarningChecks on made-up weather: hazards, radius, forecast strengths, no flicker;</li>
 * <li>5. setting a warning the way the radar's screen does: allowed values are taken, values not
 *     offered are refused; the warning is saved with the block;</li>
 * <li>6. live, on a radar built 3 blocks east of you with a redstone lamp beside it (no motor:
 *     rotation is optional): a thunderstorm warning with a storm forced over it gives 15 and
 *     lights the lamp, with nothing out of the shaft side below; with clear sky forced instead it
 *     holds 15 for the hold time, then falls to 0 and the lamp goes out, changing exactly twice
 *     (no flicker);</li>
 * <li>7. live, with the forecast: any rain within 4000 blocks over 24 hours: the output matches
 *     the reading made from the live weather and the latest forecast, and says observed or
 *     forecast as it should.</li>
 * </ol>
 * Everything placed is put back afterwards and the forced weather removed.
 */
public final class WarningTest {
    private WarningTest() {}

    private static final class Run {
        CommandSourceStack src;
        ServerPlayer player;
        Weather w;
        ServerLevel level;
        BlockPos radar, lamp, support, below;
        final Map<BlockPos, BlockState> old = new LinkedHashMap<>();
        int stage, ticks, waitSteps = -1, stormId = -1, clearId = -1, changes, lastOut, clearedAtTick = -1, fellAfter = -1;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("weather").then(Commands.literal("warnings").executes(WarningTest::start)))));
    }

    private static int start(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (run != null) { src.sendFailure(Component.literal("A warnings test is already running.")); return 0; }
        Weather w = Weather.of(p.level());
        if (w == null) { src.sendFailure(Component.literal("No running weather here (not a planet with air, or still starting).")); return 0; }
        Run r = new Run();
        r.src = src; r.player = p; r.w = w; r.level = p.serverLevel();
        say(src, "Weather warnings test:");
        List<String> lines = new ArrayList<>();
        WarningChecks.run(w.grid, w.planet.radius(), lines, r.problems);
        for (String l : lines) say(src, l);
        // the radar, a lamp east of it, stone under the lamp; the block below the radar is the shaft side
        BlockPos base = p.blockPosition().east(3);
        for (int dy = 0; dy < 8; dy++) {
            BlockPos m = base.above(dy);
            if (r.level.getBlockState(m).canBeReplaced() && r.level.getBlockState(m.east()).canBeReplaced() && r.level.getBlockState(m.below().east()).canBeReplaced()) { base = m; break; }
        }
        r.radar = base;
        r.lamp = base.east();
        r.support = base.east().below();
        r.below = base.below();
        for (BlockPos q : List.of(r.radar, r.lamp, r.support)) r.old.put(q, r.level.getBlockState(q));
        r.level.setBlockAndUpdate(r.support, Blocks.STONE.defaultBlockState());
        r.level.setBlockAndUpdate(r.radar, SpaceBlocks.WEATHER_RADAR.get().defaultBlockState());
        r.level.setBlockAndUpdate(r.lamp, Blocks.REDSTONE_LAMP.defaultBlockState());
        WeatherRadarBlockEntity be = r.level.getBlockEntity(r.radar) instanceof WeatherRadarBlockEntity x ? x : null;
        if (be == null) { say(src, "  the radar's block entity is missing"); r.problems.add("no radar block entity"); finish(r); return 0; }
        // 5. setting it as the screen does, refusing values not offered; saving and loading
        WeatherNet.configureWarning(p, new WeatherNet.WarningConfig(r.radar, Warnings.Hazard.STORM.ordinal(), 333, 0));
        boolean refused = be.hazard() == Warnings.Hazard.OFF;
        WeatherNet.configureWarning(p, new WeatherNet.WarningConfig(r.radar, Warnings.Hazard.STORM.ordinal(), 500, 6));
        boolean taken = be.hazard() == Warnings.Hazard.STORM && be.radius() == 500 && be.lead() == 6;
        CompoundTag tag = be.saveWithFullMetadata(r.level.registryAccess());
        boolean saved = tag.getInt("WarnHazard") == be.hazard().ordinal() && tag.getInt("WarnRadius") == be.radius() && tag.getInt("WarnLead") == be.lead();
        say(src, String.format("  5. setting the warning as the screen does: a radius not offered (333) refused: %s; thunderstorm, 500 blocks, +6 h taken: %s; saved with the block: %s",
                refused ? "yes" : "NO", taken ? "yes" : "NO", saved ? "yes" : "NO"));
        if (!refused) r.problems.add("a warning radius not offered was taken");
        if (!taken) r.problems.add("a valid warning setting wasn't taken");
        if (!saved) r.problems.add("the warning isn't saved with the block");
        // 6. live: observed only, a storm forced over the radar
        be.configure(Warnings.Hazard.STORM, 250, 0);
        double[] xz = WeatherRadarBlockEntity.worldXZ(r.level, r.radar);
        r.stormId = w.force("storm", xz[0], xz[1], WeatherConfig.FORCED_RADIUS.get(), 3.0);
        r.waitSteps = w.stepsDone;
        if (w.frozen) w.manualSteps += 4;
        say(src, String.format("  6. a radar with a lamp at %d %d %d (no motor), warning: thunderstorm within 250 blocks, observed only; storm forced over it...",
                r.radar.getX(), r.radar.getY(), r.radar.getZ()));
        run = r;
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        r.ticks++;
        if (r.ticks > 20 * 120) { r.problems.add("the test took over 2 minutes (weather frozen? /spacemod weather resume)"); finish(r); return; }
        WeatherRadarBlockEntity be = r.level.getBlockEntity(r.radar) instanceof WeatherRadarBlockEntity x ? x : null;
        if (be == null) { r.problems.add("the radar's block entity is gone"); finish(r); return; }
        int out = be.warningOutput();
        if (out != r.lastOut) {
            r.changes++;
            if (out == 0 && r.clearedAtTick >= 0 && r.fellAfter < 0) r.fellAfter = r.ticks - r.clearedAtTick;
            r.lastOut = out;
        }
        if (r.waitSteps >= 0) {
            if (r.w.stepsDone <= r.waitSteps) return;
            r.waitSteps = -1;
            r.ticks = 0;
            if (r.stage == 1) r.clearedAtTick = -1;
            return;
        }
        switch (r.stage) {
            case 0 -> { // storm over it
                if (r.ticks < 40) return;
                int side = r.level.getSignal(r.radar, Direction.WEST), shaft = r.level.getSignal(r.radar, Direction.UP);
                boolean lit = r.level.getBlockState(r.lamp).getValue(RedstoneLampBlock.LIT);
                say(r.src, String.format("     storm over it: output %d (%s); a side gives %d, the shaft side below %d; the lamp %s",
                        out, be.why(), side, shaft, lit ? "lit" : "NOT lit"));
                if (out != 15 || side != 15) r.problems.add("a thunderstorm over the radar didn't give 15");
                if (shaft != 0) r.problems.add("the warning powers the shaft side below");
                if (!lit) r.problems.add("the lamp beside the radar didn't light");
                int a = r.stormId;
                r.w.forced.removeIf(f -> f.id == a);
                double[] xz = WeatherRadarBlockEntity.worldXZ(r.level, r.radar);
                r.clearId = r.w.force("clear", xz[0], xz[1], WeatherConfig.FORCED_RADIUS.get(), 3.0);
                r.waitSteps = r.w.stepsDone;
                if (r.w.frozen) r.w.manualSteps += 1;
                r.changes = out == 15 ? 1 : r.changes; // count from the rise
                r.stage = 1;
            }
            case 1 -> { // clear: holds, then falls once
                if (r.clearedAtTick < 0 && be.rawWarning() == 0) r.clearedAtTick = r.ticks;
                boolean settled = r.fellAfter >= 0 && r.clearedAtTick >= 0 && r.ticks - (r.clearedAtTick + r.fellAfter) >= 10; // the lamp turns off 4 ticks later
                if (r.ticks < 20 * 20 && !settled) return;
                boolean lit = r.level.getBlockState(r.lamp).getValue(RedstoneLampBlock.LIT);
                say(r.src, String.format("     clear sky forced: output %d (%s); it fell %.1f s after the reading went to 0 (hold %.0f s); the lamp %s; output changes in all %d (expected 2)",
                        out, be.why(), r.fellAfter / 20.0, Warnings.Hold.HOLD_TICKS / 20.0, lit ? "still lit" : "out", r.changes));
                if (out != 0) r.problems.add("the warning didn't fall to 0 under clear sky");
                if (r.fellAfter >= 0 && (r.fellAfter < Warnings.Hold.HOLD_TICKS - 25 || r.fellAfter > Warnings.Hold.HOLD_TICKS + 45)) r.problems.add("the warning fell at the wrong time");
                if (r.changes != 2) r.problems.add("the warning output changed " + r.changes + " times (flicker)");
                if (lit) r.problems.add("the lamp stayed lit");
                // 7. with the forecast
                be.configure(Warnings.Hazard.PRECIPITATION, 4000, 24);
                int b = r.clearId;
                r.w.forced.removeIf(f -> f.id == b);
                r.w.manualSteps = Math.max(r.w.manualSteps, 1);
                r.ticks = 0;
                r.stage = 2;
            }
            case 2 -> {
                if (r.ticks < 60) return;
                double[] xz = WeatherRadarBlockEntity.worldXZ(r.level, r.radar);
                Warnings.Reading now = Weather.warning(r.w, Warnings.Hazard.PRECIPITATION, 4000, 24, xz[0], xz[1]);
                Forecaster.Forecast fc = r.w.forecast;
                say(r.src, String.format("  7. any rain within 4000 blocks over 24 h: output %d (%s); read from the live weather and the forecast issued at weather hour %s: %d",
                        out, be.why(), fc == null ? "none" : String.format("%.1f", fc.issueTime()), now.strength()));
                if (be.rawWarning() != now.strength()) r.problems.add("the radar's warning reading differs from the weather's");
                if (out < be.rawWarning()) r.problems.add("the output is below its reading");
                boolean saysRight = now.strength() == 15 ? be.why().contains("observed") : now.strength() > 0 ? be.why().contains("forecast") : true;
                if (!saysRight) r.problems.add("the warning doesn't say whether it is observed or forecast");
                finish(r);
            }
            default -> finish(r);
        }
    }

    private static void finish(Run r) {
        run = null;
        int a = r.stormId, b = r.clearId;
        r.w.forced.removeIf(f -> f.id == a || f.id == b);
        r.w.manualSteps = Math.max(r.w.manualSteps, 1);
        for (BlockPos q : List.of(r.lamp, r.radar, r.support)) if (r.old.containsKey(q)) r.level.setBlockAndUpdate(q, r.old.get(q));
        String verdict = r.problems.isEmpty() ? "Weather warnings test PASSED (the radar and lamp were removed again)" : "Weather warnings test found problems: " + String.join("; ", r.problems);
        say(r.src, verdict);
    }

    private static void say(CommandSourceStack src, String s) {
        src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[weather test warnings] {}", s);
    }
}
