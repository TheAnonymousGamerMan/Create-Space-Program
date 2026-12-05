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
 * Then it checks that Flight sees the pair as one engine pushing up with twice a Rocket Engine's
 * thrust, and the lone top as no engine. Both are lifted 40 blocks up at full throttle for a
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
        int tick;
        Kepler.State pairStart, loneStart;
        double startT;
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
            if (++r.tick > 200) finish(r, "the test ships never became spacecraft (no Flight Computer seen)");
            return;
        }
        r.tick++;
        if (r.tick == REGISTER) {
            // what Flight sees
            double scale = Flight.thrustScale(r.level, r.pair.logicalPose().position().y());
            double want = FlightConfig.ENGINE_THRUST.get() * ThrusterTopBlockEntity.THRUST_FACTOR * scale / a.mass;
            say(r, String.format("  with its base: %d engine(s), thrust axis %s, mass %.1f, top acceleration %.2f m/s^2 (twice a Rocket Engine: %.2f)",
                    a.engines, a.thrustLocal == null ? "none" : a.thrustLocal, a.mass, a.maxAccel, want));
            say(r, String.format("  Thruster Top alone: %d engine(s), thrust axis %s", b.engines, b.thrustLocal == null ? "none" : b.thrustLocal));
            if (a.engines != 1) r.problems.add("the Thruster counts as " + a.engines + " engines, not 1");
            if (a.thrustLocal == null || a.thrustLocal.y() < 0.999) r.problems.add("the Thruster doesn't push straight up (axis " + a.thrustLocal + ")");
            if (!(Math.abs(a.maxAccel - want) <= 0.01 * want)) r.problems.add(String.format("its top acceleration is %.2f m/s^2, not %.2f", a.maxAccel, want));
            if (b.engines != 0 || b.thrustLocal != null) r.problems.add("a Thruster Top without its base counts as an engine");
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
            if (r.tick >= REGISTER + SETTLE + FIRE) {
                double dt = Flight.time(r.level, 1.0) - r.startT;
                double pairAcc = nonGravity(pf, r.pairStart, a.latest, dt), loneAcc = nonGravity(pf, r.loneStart, b.latest, dt);
                double want = a.maxAccel;
                say(r, String.format("  at full throttle for %.2f s, 40 blocks up: with its base %.2f m/s^2 apart from gravity (expected %.2f); alone %.2f m/s^2 (expected 0)",
                        dt, pairAcc, want, loneAcc));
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
            if (c != null) { c.throttle = 0; c.forcePhysics = false; }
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
