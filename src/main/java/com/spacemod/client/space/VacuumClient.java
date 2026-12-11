package com.spacemod.client.space;

import com.spacemod.SpaceMod;
import com.spacemod.flight.OrbitalGravity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * The local player moves client-side, so the vacuum rules are applied here too:
 *  - no air drag while airborne in vacuum, and the ship's velocity kept when stepping off one
 *    (OrbitalGravity.applyDrag: Sable's inherited velocity is handed over once; adding the ship's
 *    motion ourselves as well doubled it, the "jerk" of Nov 27);
 *  - EVA thrust: while floating in vacuum, jump pushes up and sneak pushes down (2 m/s^2), so a
 *    player who drifted off a ship can get back (W/A/S/D already push sideways in the air).
 *    Dec 11: only while wearing an EVA Jetpack (SpaceGear); without one, you drift.
 * Once a second while floating, logs the client's own velocity (to compare with the server's).
 */
public final class VacuumClient {
    private VacuumClient() {}

    private static final double THRUST = 2.0 / 400.0; // blocks/tick^2

    private static boolean wasGrounded = true;
    private static long airborneSince;

    /**
     * EVA stabiliser: floating within 64 blocks of a ship with no movement key held, your velocity
     * relative to that ship fades (time constant about half a second), so stepping off a deck
     * leaves you hanging next to it instead of drifting away at walking speed forever (no drag in
     * vacuum). Holding W/A/S/D, jump or sneak moves you as usual.
     */
    private static long lastBrakeLog, lastLog;

    /**
     * EVA thrust limit: what your keys add to your velocity each tick (W/A/S/D through vanilla air
     * control, jump/sneak through THRUST) is capped at 3 m/s^2 in total; speed itself is not capped.
     * It used to be a 4 m/s limit relative to the nearest ship (vanilla air control without drag
     * adds ~8 m/s^2), and so near a ship you could never speed up enough to climb (Nov 29). Gravity
     * is left alone.
     */
    private static final double MAX_ACCEL = 3.0 / 400.0; // blocks/tick^2
    private static Vec3 lastSet;

    private static void brake(LocalPlayer p, boolean input) {
        Vec3 pos = p.position();
        dev.ryanhcode.sable.sublevel.SubLevel best = null;
        double bestD = 64 * 64;
        for (dev.ryanhcode.sable.sublevel.SubLevel s : dev.ryanhcode.sable.Sable.HELPER.getAllIntersecting(p.level(),
                new dev.ryanhcode.sable.companion.math.BoundingBox3d(pos.x - 64, pos.y - 64, pos.z - 64, pos.x + 64, pos.y + 64, pos.z + 64))) {
            if (s.isRemoved()) continue;
            var c = s.logicalPose().position();
            double d = pos.distanceToSqr(c.x(), c.y(), c.z());
            if (d < bestD) { bestD = d; best = s; }
        }
        if (best == null) return;
        Vec3 local = best.logicalPose().transformPositionInverse(pos);
        Vec3 ship = best.logicalPose().transformPosition(local).subtract(best.lastPose().transformPosition(local)); // blocks/tick
        if (ship.length() > 20) return;
        Vec3 rel = p.getDeltaMovement().subtract(ship);
        if (input) return; // keys held: thrust (limited in limitThrust), no braking
        rel = rel.scale(0.9);                       // hands off: come to rest next to the ship
        p.setDeltaMovement(ship.add(rel));
        long now = p.level().getGameTime();
        if (now - lastBrakeLog >= 20) {
            lastBrakeLog = now;
            SpaceMod.LOGGER.info("[gravity] client: EVA near ship {} ({} m away): ship {} m/s, you {} m/s relative{}",
                    best.getUniqueId().toString().substring(0, 8), String.format("%.1f", Math.sqrt(bestD)),
                    String.format("%.2f", ship.length() * 20), String.format("%.2f", rel.length() * 20), input ? " (keys held)" : "");
        }
    }

    /**
     * What changed the velocity since we last set it, besides gravity, was the keys (vanilla air
     * control); with this tick's jump/sneak thrust it is capped at MAX_ACCEL. Not after a collision
     * (that stop is real) or a jump in position (teleport, hand-off).
     */
    private static Vec3 lastPos;

    private static void limitThrust(LocalPlayer p, double up, double maxAccel) {
        Vec3 v = p.getDeltaMovement();
        boolean jumped = lastPos != null && p.position().distanceTo(lastPos) > 50;
        lastPos = p.position();
        if (lastSet == null || jumped || p.horizontalCollision || p.verticalCollision) {
            if (up != 0) p.setDeltaMovement(v.add(0, up * THRUST, 0));
            return;
        }
        Vec3 gravity = new Vec3(0, -p.getGravity(), 0);
        Vec3 change = v.subtract(lastSet).subtract(gravity);
        // more than the keys can do in a tick (vanilla air control adds at most ~0.026): something
        // else set it (a bubble's frame shift, the server's motion packet, a push): keep it
        if (change.length() > 0.1) {
            if (up != 0) p.setDeltaMovement(v.add(0, up * THRUST, 0));
            return;
        }
        Vec3 keys = change.add(0, up * THRUST, 0);
        if (keys.length() > maxAccel) keys = maxAccel <= 0 ? Vec3.ZERO : keys.scale(maxAccel / keys.length());
        p.setDeltaMovement(lastSet.add(gravity).add(keys));
    }

    public static void init() {
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Pre.class, e -> {
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer p = mc.player;
            if (p == null || mc.level == null) return;
            OrbitalGravity.applyDrag(p);
            if (p.onGround() || p.isPassenger()) wasGrounded = true;
            if (p.isPassenger() || p.onGround() || !OrbitalGravity.vacuum(p.level(), p.getY()) || p.getAbilities().flying) return;
            if (wasGrounded) { airborneSince = mc.level.getGameTime(); wasGrounded = false; lastSet = null; }
            boolean settled = mc.level.getGameTime() - airborneSince > 10; // sneak/jump held while stepping off don't count
            // the EVA Jetpack (Dec 11): only with it do your keys move you while floating free; without
            // it you drift (no thrust, no air control, no slowing near a ship)
            boolean jet = com.spacemod.content.SpaceGear.wearingJetpack(p);
            double up = jet && settled ? (p.input.jumping ? 1 : 0) - (p.input.shiftKeyDown ? 1 : 0) : 0;
            limitThrust(p, up, jet ? MAX_ACCEL : 0);
            if (jet) brake(p, up != 0 || p.input.forwardImpulse != 0 || p.input.leftImpulse != 0);
            lastSet = p.getDeltaMovement();
            long now = mc.level.getGameTime();
            if (now - lastLog >= 20) {
                lastLog = now;
                Vec3 v = p.getDeltaMovement().scale(20);
                SpaceMod.LOGGER.info("[gravity] client: velocity {} {} {} m/s, no drag {}, gravity {}",
                        String.format("%.2f", v.x), String.format("%.2f", v.y), String.format("%.2f", v.z), p.shouldDiscardFriction(),
                        String.format("%.4f", p.getGravity()));
            }
        });
    }
}
