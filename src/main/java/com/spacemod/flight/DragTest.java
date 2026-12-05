package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.planet.Atmosphere;
import dev.ryanhcode.sable.physics.config.dimension_physics.DimensionPhysicsData;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test drag: air drag on a spacecraft, measured (Nov 29).
 *
 * Builds the test rocket next to you and throws it, in physics mode, through the air at set
 * altitudes and speeds (world-frame velocity, so relative to the air, which turns with the planet
 * as the world does). Over one second (0.5 s for the fast run) it takes the ship's true inertial
 * velocity change, subtracts gravity, and compares what is left (the non-gravity acceleration)
 * with the drag the model predicts (Atmosphere, averaged over the same ticks):
 *  - each run must match within 15% + 0.05 m/s^2 (a bigger measured value would mean drag applied
 *    twice, e.g. Sable's universal drag not cancelled);
 *  - at the same speed, drag must fall with altitude;
 *  - at rest in the air (moving with the planet) and above the ceiling, it must be about 0;
 *  - at high speed the relative velocity must shrink but never reverse.
 * The density profile is also checked for continuity at the ceiling. The rocket is set down next
 * to you at the end.
 */
public final class DragTest {
    private DragTest() {}

    private record Case(String name, double altitude, double speed, int ticks) {}

    private static final class Run {
        CommandSourceStack src;
        ServerLevel level;
        ServerSubLevel ship;
        double px, pz;
        List<Case> cases;
        int index = -1, tick;
        Kepler.State start;
        double startT, sumPredicted, startSpeed;
        int samples;
        double[] measured;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;
    private static final int SETTLE = 4;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("drag").executes(c -> start(c.getSource())))));
    }

    private static int start(CommandSourceStack src) {
        if (run != null) { src.sendFailure(Component.literal("A drag test is already running.")); return 0; }
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        ServerLevel level = p.serverLevel();
        Atmosphere.Air air = Atmosphere.of(level.dimension());
        if (Flight.frame(level) == null || !air.any()) { src.sendFailure(Component.literal("Stand on a planet with air (the Overworld).")); return 0; }
        double c = air.ceiling();
        List<Case> cases = new ArrayList<>();
        // altitudes kept above the highest terrain (about 75 m here) and inside the loaded area
        for (double f : new double[]{0.40, 0.58, 0.75, 0.90}) cases.add(new Case("60 m/s", Math.round(c * f), 60, 20));
        cases.add(new Case("60 m/s above the ceiling", c + 25, 60, 20));
        cases.add(new Case("moving with the air", Math.round(c * 0.40), 0, 20));
        cases.add(new Case("250 m/s", Math.round(c * 0.40), 250, 10));
        BlockPos base = p.blockPosition().offset(6, 2, 0);
        ServerSubLevel ship = com.spacemod.command.FlightCommand.buildTestShip(level, base, net.minecraft.core.Direction.NORTH);
        if (ship == null) { src.sendFailure(Component.literal("Sable couldn't assemble the test rocket.")); return 0; }
        Run r = new Run();
        r.src = src;
        r.level = level;
        r.ship = ship;
        r.px = p.getX();
        r.pz = p.getZ();
        r.cases = cases;
        r.measured = new double[cases.size()];
        run = r;
        say(r, String.format("Drag test: air here: sea-level density %.4f, scale height %.0f m, ceiling %.0f m, Cd %.2f; Sable's universal drag %.3f (cancelled for spacecraft)",
                air.seaLevelDensity(), air.scaleHeight(), air.ceiling(), Atmosphere.dragCoefficient(), DimensionPhysicsData.getUniversalDrag(level)));
        // the density profile: continuous to 0 at the ceiling, falling with height
        double prev = Double.MAX_VALUE;
        StringBuilder sb = new StringBuilder("  density by altitude:");
        for (double h = 0; h <= c + 1e-9; h += c / 8) {
            double d = air.density(h);
            sb.append(String.format(" %.0f m %.5f", h, d));
            if (d > prev + 1e-12) r.problems.add(String.format("density rises with height at %.0f m", h));
            prev = d;
        }
        say(r, sb.toString());
        double below = air.density(c - 0.01), step = air.density(c - 0.02) - below;
        if (below > air.seaLevelDensity() * 1e-6 || Math.abs(step) > air.seaLevelDensity() * 1e-6)
            r.problems.add(String.format("density doesn't reach 0 smoothly at the ceiling (%.2e just below it)", below));
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        if (r.ship.isRemoved()) { finish(r, "the rocket was removed"); return; }
        Craft c = Flight.craft(r.ship);
        PlanetFrame pf = Flight.frame(r.level);
        if (c == null || pf == null) return; // not registered yet
        if (r.index < 0 || r.tick >= SETTLE + r.cases.get(r.index).ticks()) {
            if (r.index >= 0) measure(r, c, pf);
            r.index++;
            if (r.index >= r.cases.size()) { finish(r, null); return; }
            Case k = r.cases.get(r.index);
            double y = r.level.getSeaLevel() + k.altitude();
            double back = k.speed() * k.ticks() / 20.0 / 2.0;
            c.forcePhysics = true;
            Flight.place(SubLevelPhysicsSystem.get(r.level), r.ship, new Vector3d(r.px - back, y, r.pz + 12), new Quaterniond(), new Vector3d(k.speed(), 0, 0));
            c.bias = D3.ZERO; // a placement, not a coast: no averaging carried over (FlightStep)
            c.patch = null;
            c.pendingTurn = D3.ZERO;
            c.lastOmega = D3.ZERO;
            r.tick = 0;
            r.samples = 0;
            r.sumPredicted = 0;
            return;
        }
        r.tick++;
        if (r.tick == SETTLE) {
            r.start = c.latest;
            r.startT = Flight.time(r.level, 1.0);
            r.startSpeed = c.airSpeed;
        } else if (r.tick > SETTLE) {
            r.sumPredicted += c.dragAccel;
            r.samples++;
        }
    }

    private static void measure(Run r, Craft c, PlanetFrame pf) {
        Case k = r.cases.get(r.index);
        double t1 = Flight.time(r.level, 1.0), dt = t1 - r.startT;
        if (r.start == null || c.latest == null || dt <= 0) { r.problems.add(k.name() + " at " + k.altitude() + " m: no measurement"); return; }
        D3 g = Kepler.gravity(pf.mu, r.start.r()).add(Kepler.gravity(pf.mu, c.latest.r())).scale(0.5);
        D3 nonGrav = c.latest.v().sub(r.start.v()).scale(1.0 / dt).sub(g);
        double measured = nonGrav.length(), predicted = r.samples == 0 ? 0 : r.sumPredicted / r.samples;
        r.measured[r.index] = measured;
        boolean ok = Math.abs(measured - predicted) <= 0.15 * predicted + 0.05;
        say(r, String.format("  %-26s at %4.0f m: air speed %.1f -> %.1f m/s | drag predicted %.3f, measured %.3f m/s^2 | area %.1f m^2, mass %.1f%s",
                k.name(), k.altitude(), r.startSpeed, c.airSpeed, predicted, measured, c.dragArea, c.mass, ok ? "" : "  <-- off"));
        if (!ok) r.problems.add(String.format("%s at %.0f m: measured %.3f m/s^2 against %.3f predicted%s", k.name(), k.altitude(), measured, predicted,
                measured > predicted ? " (drag applied more than once?)" : ""));
        if (k.speed() >= 200 && !(c.airSpeed > 0 && c.airSpeed < r.startSpeed))
            r.problems.add(String.format("at %.0f m/s the air speed went %.1f -> %.1f (should shrink, never reverse)", k.speed(), r.startSpeed, c.airSpeed));
    }

    private static void finish(Run r, String abort) {
        run = null;
        Craft c = Flight.craft(r.ship);
        if (!r.ship.isRemoved()) {
            if (c != null) c.forcePhysics = false;
            int gx = (int) Math.floor(r.px) + 6, gz = (int) Math.floor(r.pz);
            int gy = r.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, gx, gz) + 3;
            Flight.place(SubLevelPhysicsSystem.get(r.level), r.ship, new Vector3d(gx + 0.5, gy, gz + 0.5), new Quaterniond(), new Vector3d());
        }
        if (abort != null) { say(r, "Drag test stopped: " + abort); return; }
        // falls with altitude (the four 60 m/s runs), about 0 above the ceiling and moving with the air
        for (int i = 1; i < 4; i++) if (!(r.measured[i] < r.measured[i - 1])) r.problems.add(String.format("drag didn't fall with altitude between runs %d and %d", i, i + 1));
        if (r.measured[4] > 0.05) r.problems.add(String.format("above the ceiling there is still %.3f m/s^2 of drag", r.measured[4]));
        if (r.measured[5] > 0.05) r.problems.add(String.format("moving with the air there is still %.3f m/s^2 of drag", r.measured[5]));
        if (r.problems.isEmpty()) say(r, "Drag test PASSED.");
        else {
            say(r, "Drag test: " + r.problems.size() + " problem(s):");
            for (String s : r.problems) say(r, "  - " + s);
        }
    }

    private static void say(Run r, String s) {
        r.src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[drag test] {}", s);
    }
}
