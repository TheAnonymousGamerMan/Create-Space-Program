package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.content.SpaceBlocks;
import com.spacemod.content.ThrusterTopBlockEntity;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.PlanetFrame;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test thruster (Dec 2): the Thruster (a Thruster Top on a Thruster Base) works as an
 * engine. It builds two small ships next to you: one with the pair, one with a Thruster Top alone.
 * Then it checks that Flight sees the pair as one engine pushing up with THRUST_FACTOR engine units
 * of thrust, and the lone top as no engine. Both are lifted 40 blocks up at full throttle for a
 * second; it measures each ship's acceleration apart from gravity (the pair: thrust / mass, within
 * 15%; the lone top: none), then sets them down where they started. PASSED or the problems.
 */
public final class ThrusterTest {
    private ThrusterTest() {}

    private static final int REGISTER = 10, SETTLE = 4, FIRE = 20;

    private static final class Run {
        CommandSourceStack src;
        ServerLevel level;
        ServerSubLevel pair, lone;
        BlockPos pairAt, loneAt;
        int tick, waitTicks;
        Kepler.State pairStart, loneStart;
        double startT;
        double sumAcc; // the expected acceleration summed over the firing, and how many ticks (Dec 10)
        int nAcc;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("thruster").executes(c -> start(c.getSource())))));
    }

    private static int start(CommandSourceStack src) {
        if (run != null) { src.sendFailure(Component.literal("A thruster test is already running.")); return 0; }
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        ServerLevel level = p.serverLevel();
        if (Flight.frame(level) == null) { src.sendFailure(Component.literal("Stand on a round planet (the Overworld, the Moon, Mars).")); return 0; }
        Run r = new Run();
        r.src = src;
        r.level = level;
        r.pairAt = p.blockPosition().offset(6, 2, 0);
        r.loneAt = p.blockPosition().offset(-6, 2, 0);
        r.pair = build(level, r.pairAt, true);
        r.lone = build(level, r.loneAt, false);
        if (r.pair == null || r.lone == null) { src.sendFailure(Component.literal("Sable couldn't assemble the test ships.")); return 0; }
        run = r;
        say(r, "Thruster test: a ship with a Thruster (top on base) 6 blocks east of you, one with a Thruster Top alone 6 blocks west...");
        return 1;
    }

    /** A 3x3 iron deck with a Flight Computer, and under its middle a Thruster Top (with its base under it if withBase). */
    private static ServerSubLevel build(ServerLevel level, BlockPos base, boolean withBase) {
        List<BlockPos> blocks = new ArrayList<>();
        if (withBase) set(level, blocks, base, SpaceBlocks.THRUSTER_BASE.get().defaultBlockState());
        set(level, blocks, base.above(), SpaceBlocks.THRUSTER_TOP.get().defaultBlockState());
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                set(level, blocks, base.offset(dx, 2, dz), Blocks.IRON_BLOCK.defaultBlockState());
        BlockState computer = SpaceBlocks.FLIGHT_COMPUTER.get().defaultBlockState()
                .setValue(com.spacemod.content.FlightComputerBlock.FACING, Direction.UP)
                .setValue(com.spacemod.content.FlightComputerBlock.TOP, Direction.NORTH);
        set(level, blocks, base.offset(0, 3, 0), computer);
        BlockPos min = base.offset(-1, 0, -1), max = base.offset(1, 3, 1);
        return dev.ryanhcode.sable.api.SubLevelAssemblyHelper.assembleBlocks(level, base.above(2), blocks,
                new dev.ryanhcode.sable.companion.math.BoundingBox3i(min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(), max.getZ()));
    }

    private static void set(ServerLevel level, List<BlockPos> list, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, 3);
        list.add(pos);
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        if (r.pair.isRemoved() || r.lone.isRemoved()) { finish(r, "a test ship was removed"); return; }
        Craft a = Flight.craft(r.pair), b = Flight.craft(r.lone);
        PlanetFrame pf = Flight.frame(r.level);
        if (a == null || b == null || pf == null) {
            if (++r.waitTicks > 200) finish(r, "the test ships never became spacecraft (no Flight Computer seen)");
            return;
        }
        // These ships have no tanks. Enable thrust before guidance measures acceleration.
        a.freeFuel = b.freeFuel = true;
        r.tick++;
        if (r.tick == REGISTER) {
            // what Flight sees
            double scale = Flight.thrustScale(r.level, r.pair.logicalPose().position().y());
            double want = FlightConfig.ENGINE_THRUST.get() * ThrusterTopBlockEntity.THRUST_FACTOR * scale / a.mass;
            say(r, String.format("  with its base: %d engine(s), thrust axis %s, mass %.1f, top acceleration %.2f m/s^2 (expected %.2f)",
                    a.engines, a.thrustLocal == null ? "none" : a.thrustLocal, a.mass, a.maxAccel, want));
            say(r, String.format("  Thruster Top alone: %d engine(s), thrust axis %s", b.engines, b.thrustLocal == null ? "none" : b.thrustLocal));
            if (a.engines != 1) r.problems.add("the Thruster counts as " + a.engines + " engines, not 1");
            if (a.thrustLocal == null || a.thrustLocal.y() < Math.cos(Math.toRadians(8))) r.problems.add("the Thruster doesn't push straight up (axis " + a.thrustLocal + ")");
            if (!(Math.abs(a.maxAccel - want) <= 0.01 * want)) r.problems.add(String.format("its top acceleration is %.2f m/s^2, not %.2f", a.maxAccel, want));
            if (b.engines != 0 || b.thrustLocal != null) r.problems.add("a Thruster Top without its base counts as an engine");
            // the gimbal (Dec 10, its maths): an engine 3 blocks below the centre of mass, asked to pitch,
            // leans its push so the extra torque turns the ship the way asked, at most Gimbal.MAX
            {
                double[] ax = {0, 1, 0}, lever = {0, -3, 0};
                double[][] turns = {{1, 0, 0}, {0, 0, -1}, {0.5, 0, 0.5}, {0, 1, 0}};
                StringBuilder sb = new StringBuilder();
                for (double[] tu : turns) {
                    double[] g = com.spacemod.content.Gimbal.target(tu, lever, ax);
                    double[] d = com.spacemod.content.Gimbal.direction(ax, g);
                    double[] tq = {lever[1] * d[2] - lever[2] * d[1], lever[2] * d[0] - lever[0] * d[2], lever[0] * d[1] - lever[1] * d[0]};
                    double deg = Math.toDegrees(Math.sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2]));
                    double along = tq[0] * tu[0] + tq[1] * tu[1] + tq[2] * tu[2];
                    sb.append(String.format(" turn (%.1f %.1f %.1f): %.1f deg;", tu[0], tu[1], tu[2], deg));
                    boolean roll = tu[1] != 0 && tu[0] == 0 && tu[2] == 0; // about the thrust axis: a single engine can't help
                    if (roll ? deg > 1e-6 : (along <= 0 || deg > Math.toDegrees(com.spacemod.content.Gimbal.MAX) + 1e-6))
                        r.problems.add(String.format("the gimbal leans wrongly for a turn (%.1f %.1f %.1f)", tu[0], tu[1], tu[2]));
                }
                say(r, "  gimbal (an engine 3 below the centre of mass):" + sb);
            }
            // the tiers (Dec 10): each base better than the one before in every way, and the push and
            // the vacuum strength a Thruster Top reads from its base
            {
                com.spacemod.content.ThrusterTier[] ts = com.spacemod.content.ThrusterTier.values();
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < ts.length; i++) {
                    com.spacemod.content.ThrusterTier t = ts[i];
                    double space = Flight.thrustScale(r.level, 1e9, t.space); // high above: the space value
                    sb.append(String.format(" %s x%.1f push, %.0f deg gimbal, %.3f in space, fuel x%.2f;", t.material, t.thrust, t.gimbalDeg, space, t.fuel));
                    if (i > 0) {
                        com.spacemod.content.ThrusterTier p = ts[i - 1];
                        if (!(t.thrust > p.thrust && t.gimbalDeg > p.gimbalDeg && t.space > p.space && t.fuel < p.fuel))
                            r.problems.add("the " + t.material + " base isn't better than the " + p.material + " one in every way");
                    }
                }
                say(r, "  tiers:" + sb);
                if (r.pair.getPlot() != null) {
                    for (dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor act : r.pair.getPlot().getBlockEntityActors()) {
                        if (act instanceof ThrusterTopBlockEntity top) {
                            if (top.tier() != com.spacemod.content.ThrusterTier.IRON) r.problems.add("the test Thruster's base reads as tier " + top.tier());
                            if (Math.abs(top.thrustFactor() - ThrusterTopBlockEntity.THRUST_FACTOR) > 1e-9) r.problems.add("an iron Thruster's push isn't THRUST_FACTOR engine units");
                        }
                    }
                }
            }
            // lift both clear of the ground and fire
            for (ServerSubLevel s : new ServerSubLevel[]{r.pair, r.lone}) {
                Craft c = Flight.craft(s);
                Vector3d at = s.logicalPose().position();
                c.forcePhysics = true;
                Flight.place(SubLevelPhysicsSystem.get(r.level), s, new Vector3d(at.x, at.y + 40, at.z), new Quaterniond(), new Vector3d());
                c.bias = D3.ZERO;
                c.patch = null;
                c.pendingTurn = D3.ZERO;
                c.lastOmega = D3.ZERO;
                c.throttle = 1.0;
            }
        } else if (r.tick == REGISTER + SETTLE) {
            r.pairStart = a.latest;
            r.loneStart = b.latest;
            r.startT = Flight.time(r.level, 1.0);
        } else if (r.tick > REGISTER + SETTLE) {
            a.throttle = 1.0; // nobody aboard to change it, but keep it there
            b.throttle = 1.0;
            // the expected acceleration changes as the ship climbs through the band where the
            // engines' strength fades to its space value (Dec 10: on this world that starts about
            // Y 70, so the test 40 blocks over a player at Y 82 compared a second's average with the
            // last tick's value, 33.66 against 23.10): its average over the same ticks
            if (Double.isFinite(a.maxAccel)) { r.sumAcc += a.maxAccel; r.nAcc++; }
            if (r.tick >= REGISTER + SETTLE + FIRE) {
                double dt = Flight.time(r.level, 1.0) - r.startT;
                double pairAcc = nonGravity(pf, r.pairStart, a.latest, dt), loneAcc = nonGravity(pf, r.loneStart, b.latest, dt);
                double want = r.nAcc > 0 ? r.sumAcc / r.nAcc : a.maxAccel;
                say(r, String.format("  at full throttle for %.2f s, 40 blocks up: with its base %.2f m/s^2 apart from gravity (expected %.2f, its average over the firing; %.2f at the end); alone %.2f m/s^2 (expected 0)",
                        dt, pairAcc, want, a.maxAccel, loneAcc));
                // the base's drawn tilt now (with nobody steering, small)
                for (dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor act : r.pair.getPlot().getBlockEntityActors()) {
                    if (act instanceof ThrusterTopBlockEntity top && top.getLevel() != null
                            && top.getLevel().getBlockEntity(top.getBlockPos().below()) instanceof com.spacemod.content.ThrusterBaseBlockEntity base) {
                        say(r, String.format("  the Thruster Base's gimbal now: %.2f deg (nobody steering)", Math.toDegrees(Math.sqrt(base.tx * base.tx + base.ty * base.ty + base.tz * base.tz))));
                        break;
                    }
                }
                if (!(Math.abs(pairAcc - want) <= 0.15 * want + 0.1)) r.problems.add(String.format("the Thruster gave %.2f m/s^2, expected %.2f", pairAcc, want));
                if (loneAcc > 0.3) r.problems.add(String.format("the lone Thruster Top pushed its ship (%.2f m/s^2)", loneAcc));
                finish(r, null);
            }
        }
    }

    /** Acceleration apart from gravity between two states dt apart (m/s^2); NaN without states. */
    private static double nonGravity(PlanetFrame pf, Kepler.State s0, Kepler.State s1, double dt) {
        if (s0 == null || s1 == null || dt <= 0) return Double.NaN;
        D3 g = Kepler.gravity(pf.mu, s0.r()).add(Kepler.gravity(pf.mu, s1.r())).scale(0.5);
        return s1.v().sub(s0.v()).scale(1.0 / dt).sub(g).length();
    }

    private static void finish(Run r, String abort) {
        run = null;
        Object[][] ships = {{r.pair, r.pairAt}, {r.lone, r.loneAt}};
        for (Object[] o : ships) {
            ServerSubLevel s = (ServerSubLevel) o[0];
            BlockPos at = (BlockPos) o[1];
            if (s.isRemoved()) continue;
            Craft c = Flight.craft(s);
            if (c != null) { c.throttle = 0; c.forcePhysics = false; c.freeFuel = false; }
            Flight.place(SubLevelPhysicsSystem.get(r.level), s, new Vector3d(at.getX() + 0.5, at.getY() + 2.5, at.getZ() + 0.5), new Quaterniond(), new Vector3d());
        }
        if (abort != null) { say(r, "Thruster test stopped: " + abort); return; }
        if (r.problems.isEmpty()) say(r, "Thruster test PASSED");
        else say(r, "Thruster test found problems: " + String.join("; ", r.problems));
    }

    private static void say(Run r, String s) {
        r.src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[thruster test] {}", s);
    }
}
