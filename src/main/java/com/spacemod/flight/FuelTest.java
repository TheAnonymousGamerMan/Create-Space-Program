package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.content.SpaceFluids;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.PlanetFrame;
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
 * /spacemod test fuel (Dec 11): Rocket Fuel. It checks the fluid, its bucket and its Create Mixer
 * recipe are there, then builds the test rocket next to you (its Create Fluid Tank fills itself) and
 * checks: the tank is found full, the delta-v readout is fuel x fuelImpulse / mass; lifted 40 blocks
 * and fired at full throttle for a second, the fuel goes down by the impulse given over fuelImpulse
 * (within 15%); with the tank emptied, the engine stops (no push, top acceleration 0). Then it sets
 * the rocket down and fills the tank again. PASSED or the problems.
 */
public final class FuelTest {
    private FuelTest() {}

    private static final int FIRE = 20, DRY = 20, WAIT = 300;

    private static final class Run {
        CommandSourceStack src;
        ServerLevel level;
        ServerSubLevel ship;
        BlockPos at;
        int tick, stage, stageTick;
        long fuel0;
        double fullMass;
        double impulse; // expected impulse summed over the firing (mass x top acceleration x dt)
        Kepler.State s0;
        double t0;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("fuel").executes(c -> start(c.getSource())))));
    }

    private static int start(CommandSourceStack src) {
        if (run != null) { src.sendFailure(Component.literal("A fuel test is already running.")); return 0; }
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        ServerLevel level = p.serverLevel();
        if (Flight.frame(level) == null) { src.sendFailure(Component.literal("Stand on a round planet (the Overworld, the Moon, Mars).")); return 0; }
        Run r = new Run();
        r.src = src;
        r.level = level;
        // the fluid, bucket and recipe
        if (SpaceFluids.ROCKET_FUEL.get() == null || SpaceFluids.ROCKET_FUEL_BUCKET.get().content != SpaceFluids.ROCKET_FUEL.get())
            r.problems.add("the Rocket Fuel bucket doesn't hold Rocket Fuel");
        boolean recipe = level.getServer().getRecipeManager().byKey(SpaceMod.id("mixing/rocket_fuel")).isPresent();
        if (!recipe) r.problems.add("the Create Mixer recipe spacemod:mixing/rocket_fuel isn't loaded");
        r.at = p.blockPosition().offset(6, 2, 0);
        r.ship = com.spacemod.command.FlightCommand.buildTestShip(level, r.at, net.minecraft.core.Direction.NORTH);
        if (r.ship == null) { src.sendFailure(Component.literal("Sable couldn't assemble the test rocket.")); return 0; }
        run = r;
        say(r, "Fuel test: Rocket Fuel " + (r.problems.isEmpty() ? "and its bucket and Mixer recipe are there" : "has problems") + "; the test rocket 6 blocks east of you, waiting for its tank to fill...");
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        if (r.ship.isRemoved()) { finish(r, "the rocket was removed"); return; }
        Craft c = Flight.craft(r.ship);
        PlanetFrame pf = Flight.frame(r.level);
        r.tick++;
        if (c == null || pf == null) {
            if (r.tick > 200) finish(r, "the rocket never became a spacecraft");
            return;
        }
        c.freeFuel = false;
        switch (r.stage) {
            case 0 -> { // wait for the tank to be found and filled
                if (c.fuel > 0 && c.fuelTanks != null) {
                    double want = Fuel.deltaV(c.fuel, c.mass, c.fuelFactor);
                    r.fullMass = c.mass;
                    say(r, String.format("  tank: %d found, %,d / %,d mB; mass %.1f, fuel use x%.2f: delta-v %.1f m/s (expected %.1f)",
                            c.fuelTanks.size(), c.fuel, c.fuelCapacity, c.mass, c.fuelFactor, c.deltaV, want));
                    if (c.fuel < c.fuelCapacity) r.problems.add(String.format("the tank wasn't filled (%d of %d mB)", c.fuel, c.fuelCapacity));
                    if (!(Math.abs(c.deltaV - want) <= 0.01 * want)) r.problems.add(String.format("delta-v reads %.1f, expected %.1f", c.deltaV, want));
                    // lift clear and fire
                    Vector3d p = r.ship.logicalPose().position();
                    c.forcePhysics = true;
                    Flight.place(SubLevelPhysicsSystem.get(r.level), r.ship, new Vector3d(p.x, p.y + 40, p.z), new Quaterniond(), new Vector3d());
                    c.bias = D3.ZERO;
                    c.patch = null;
                    c.pendingTurn = D3.ZERO;
                    c.lastOmega = D3.ZERO;
                    r.stage = 1;
                    r.stageTick = r.tick;
                } else if (r.tick > WAIT) finish(r, String.format("the tank never filled (%d tank(s) found, %d mB)", c.fuelTanks == null ? 0 : c.fuelTanks.size(), c.fuel));
            }
            case 1 -> { // settle, then fire
                if (r.tick - r.stageTick == 4) {
                    r.fuel0 = c.fuel;
                    r.impulse = 0;
                    c.throttle = 1.0;
                    r.stage = 2;
                    r.stageTick = r.tick;
                }
            }
            case 2 -> {
                c.throttle = 1.0;
                if (c.maxAccel > 0) r.impulse += c.mass * c.maxAccel * 0.05;
                if (r.tick - r.stageTick >= FIRE) {
                    c.throttle = 0;
                    long used = r.fuel0 - c.fuel;
                    double want = r.impulse / FlightConfig.FUEL_IMPULSE.get() * c.fuelFactor;
                    say(r, String.format("  fired 1 s at full throttle: %,d mB burned (expected %.0f from the push), %,d mB left, delta-v now %.1f m/s",
                            used, want, c.fuel, c.deltaV));
                    if (!(Math.abs(used - want) <= 0.15 * want + 5)) r.problems.add(String.format("burned %d mB, expected %.0f", used, want));
                    // empty the tank and try again
                    int out = Fuel.empty(c.fuelTanks);
                    // Spend the last prepaid fraction before measuring a completely dry engine.
                    double unit = FlightConfig.FUEL_IMPULSE.get();
                    double expected = c.fuelMeter.credit() * unit;
                    double paid = Fuel.takeImpulse(c, 2 * unit, 1.0);
                    if (Math.abs(paid - expected) > 1e-9 || Fuel.takeImpulse(c, unit, 1.0) != 0)
                        r.problems.add("the dry engine could not account for its final fraction of fuel");
                    // and stop it where it is: still climbing fast after the burn, air drag alone read as a push (Dec 11: 1.63 m/s^2)
                    Vector3d here = r.ship.logicalPose().position();
                    Flight.place(SubLevelPhysicsSystem.get(r.level), r.ship, new Vector3d(here.x, here.y, here.z), new Quaterniond(), new Vector3d());
                    say(r, String.format("  emptied the tank (%,d mB taken out); firing again...", out));
                    r.stage = 3;
                    r.stageTick = r.tick;
                }
            }
            case 3 -> {
                if (r.tick - r.stageTick == 3) { // the readouts have caught up
                    r.s0 = c.latest;
                    r.t0 = Flight.time(r.level, 1.0);
                    c.throttle = 1.0;
                } else if (r.tick - r.stageTick > 3) {
                    c.throttle = 1.0;
                    if (r.tick - r.stageTick >= 3 + DRY) {
                        c.throttle = 0;
                        double dt = Flight.time(r.level, 1.0) - r.t0;
                        double acc = nonGravity(pf, r.s0, c.latest, dt);
                        say(r, String.format("  with no fuel: %.2f m/s^2 apart from gravity (expected 0), top acceleration %.2f, engines %s",
                                acc, c.maxAccel, c.hasFuel ? "still firing" : "stopped"));
                        if (c.hasFuel) r.problems.add("the ship still counts as having fuel");
                        if (c.maxAccel > 0) r.problems.add("the top acceleration isn't 0 with no fuel");
                        if (acc > 0.3) r.problems.add(String.format("it still pushed (%.2f m/s^2) with no fuel", acc));
                        finish(r, null);
                    }
                }
            }
            default -> {}
        }
    }

    private static double nonGravity(PlanetFrame pf, Kepler.State s0, Kepler.State s1, double dt) {
        if (s0 == null || s1 == null || dt <= 0) return Double.NaN;
        D3 g = Kepler.gravity(pf.mu, s0.r()).add(Kepler.gravity(pf.mu, s1.r())).scale(0.5);
        return s1.v().sub(s0.v()).scale(1.0 / dt).sub(g).length();
    }

    private static void finish(Run r, String abort) {
        run = null;
        if (r.ship != null && !r.ship.isRemoved()) {
            Craft c = Flight.craft(r.ship);
            if (c != null) {
                c.throttle = 0;
                c.forcePhysics = false;
                if (c.fuelTanks != null) Fuel.fill(c.fuelTanks); // fill it again for whoever uses it next
            }
            Flight.place(SubLevelPhysicsSystem.get(r.level), r.ship, new Vector3d(r.at.getX() + 0.5, r.at.getY() + 1.5, r.at.getZ() + 0.5), new Quaterniond(), new Vector3d());
        }
        if (abort != null) { say(r, "Fuel test stopped: " + abort); return; }
        if (r.problems.isEmpty()) say(r, "Fuel test PASSED");
        else say(r, "Fuel test found problems: " + String.join("; ", r.problems));
    }

    private static void say(Run r, String s) {
        r.src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[fuel test] {}", s);
    }
}
