package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.FlightStep;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.planet.Frames;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import dev.ryanhcode.sable.Sable;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Players and mobs in orbit fall together with their ships ("float with the ship", user, Nov 27).
 *
 * On a round planet, vanilla gravity pulls every entity straight down at full strength, while a
 * ship in orbit gets inverse-square gravity minus the curvature of its path (FlightStep), so in a
 * circular orbit it keeps its height. A player stepping off fell away from it. Here each entity
 * high up gets the gravity it would really feel in the planet's turning frame for its own motion:
 *
 *     apparent g = GM/r^2 - u^2/r        (u = its inertial speed across the sky)
 *
 * as a scale on its gravity attribute: about 0 in a circular orbit, partial on a suborbital arc,
 * the full surface value when standing still. It fades in over the atmosphere's top 100 m, like
 * the ships' own orbital behaviour. In the space dimension SpaceBubbles handles the same (zero
 * gravity, the frame being in free fall).
 *
 * Touching a ship ("boots"): an entity on or right next to a ship keeps at least BOOTS of its
 * normal gravity, so it can still land on the deck, walk and jump; one step off and it floats.
 */
public final class OrbitalGravity {
    private OrbitalGravity() {}

    public static final ResourceLocation ID = SpaceMod.id("planet_gravity"); // same modifier as PlanetGravity
    /** Gravity kept while touching a ship, as a fraction of normal. */
    public static final double BOOTS = 0.15;

    private static final Map<Entity, Vec3> LAST = new WeakHashMap<>();

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        PlanetFrame pf = Flight.frame(level);
        Planet planet = Planets.round(level.dimension());
        if (pf == null || planet == null) return;
        double top = Flight.atmosphereTop(level), from = top - 100.0;
        double t = Flight.time(level, 0);
        for (Entity e : level.getAllEntities()) {
            if (!(e instanceof LivingEntity living)) continue;
            applyDrag(living);
            Vec3 last = LAST.put(e, e.position());
            // the world's own gravity, or the Overworld's with gravity boots on (Dec 8)
            double surface = com.spacemod.content.GravityBoots.surfaceScale(living, planet.gravity());
            if (e.getY() < from - 20) {
                set(living, surface); // normal here (set() only acts on a change: coming down, boots on or off)
                continue;
            }
            // near the ground (Dec 8, user: "on Pluto and some planets gravity is a bit wonky"): the
            // apparent-gravity blend below began at the airless worlds' "atmosphere top" less 100 m,
            // which on the small moons is under the ground, so walking and jumping got orbital gravity:
            // GM/r^2 - u^2/r, with r only a few hundred blocks, lost up to a third of the pull when
            // running on Pluto (u^2/r = 0.2 of 0.62 m/s^2) and all of it on Charon, and it changed with
            // every step. Now full surface gravity up to NEAR_GROUND (48) blocks above the ground,
            // fading into the orbital value over the next FADE (96).
            double nearGround = groundBlend(level, e);
            if (nearGround <= 0) {
                set(living, surface);
                continue;
            }
            if (e.getVehicle() != null) continue; // seated: the seat carries it
            Vec3 step = last != null ? e.position().subtract(last) : Vec3.ZERO;
            // players: their own motion; a jump over 30 m in a tick is a teleport, not motion
            Vec3 v = e instanceof ServerPlayer ? (step.length() < 30 ? step.scale(20) : Vec3.ZERO) : e.getDeltaMovement().scale(20);
            double scale;
            try {
                Kepler.State s = FlightStep.now(pf, new FlightStep.In(e.getX(), e.getY(), e.getZ(), v.x, v.y, v.z,
                        Frames.guessHome(pf.atlas, e.getX(), e.getZ()), null, t, 0)).state();
                double r = s.r().length();
                D3 rh = s.r().scale(1.0 / r);
                double vr = s.v().dot(rh);
                double u2 = Math.max(0, s.v().lengthSq() - vr * vr);
                double apparent = pf.mu / (r * r) - u2 / r;
                double orbit = Math.max(0, Math.min(1, apparent / pf.surfaceGravity)) * planet.gravity();
                double b = Math.min(nearGround, Math.max(0, Math.min(1, (e.getY() - from) / 100.0)));
                scale = (1 - b) * surface + b * orbit;
                // floating free in vacuum: the heading ball and own orbit for the player (EVA)
                if (e instanceof ServerPlayer sp && e.getY() >= top - 20 && !onShip(e) && Flight.shipOf(sp) == null) {
                    EvaTelemetry.planet(level, pf, sp, s, t, Frames.guessHome(pf.atlas, e.getX(), e.getZ()));
                }
            } catch (RuntimeException ex) {
                continue;
            }
            boolean ship = onShip(e);
            if (ship) scale = Math.max(scale, BOOTS * surface);
            set(living, scale);
            debug(living, ship, scale, v);
        }
    }

    /**
     * Full surface gravity this far above the ground, then fading to orbital over FADE blocks. Dec 8
     * (user: "Charon's gravity is not working still"): first 16 and 64, but at Charon's 0.45 m/s^2 a
     * plain jump rises some 25 blocks (vanilla's jump speed against 1/24 of the Overworld's pull), so
     * every jump went into the fade and came down floating; and on a world 81 blocks in radius the
     * orbital lightening u^2/r takes most of the pull at running speed. Now 48 and 96: no jump gets
     * there, while a low orbit (300 m hand-off) is still well above it, so stepping off a ship there
     * still floats.
     */
    public static final double NEAR_GROUND = 48, FADE = 96;

    /** 0 within NEAR_GROUND blocks of the ground under the entity, 1 from NEAR_GROUND + FADE up (1 over unloaded ground). */
    static double groundBlend(ServerLevel level, Entity e) {
        if (e.onGround()) return 0;
        double ground = groundBelow(level, e);
        return Double.isNaN(ground) ? 1 : groundBlend(e.getY(), ground);
    }

    /**
     * The top of the first solid block under the entity, looking down at most NEAR_GROUND + FADE
     * blocks; NaN if none (or not loaded). Dec 8: the heightmap was used first, but on Charon
     * (512 blocks round) it said the ground was far below a player standing on it, so walking there
     * still got orbital gravity; reading the blocks themselves can't be wrong that way.
     */
    public static double groundBelow(ServerLevel level, Entity e) {
        net.minecraft.core.BlockPos.MutableBlockPos p = e.blockPosition().mutable();
        int y0 = p.getY(), min = level.getMinBuildHeight();
        for (int dy = 0; dy <= NEAR_GROUND + FADE && y0 - dy >= min; dy++) {
            p.setY(y0 - dy);
            if (!level.isLoaded(p)) return Double.NaN;
            if (!level.getBlockState(p).getCollisionShape(level, p).isEmpty()) return y0 - dy + 1;
        }
        return Double.NaN;
    }

    /** Pure: the blend at height y over ground at groundY (the first free block). */
    public static double groundBlend(double y, double groundY) {
        return Math.max(0, Math.min(1, (y - groundY - NEAR_GROUND) / FADE));
    }

    /**
     * Vacuum: the space dimension, or above the atmosphere of a round planet. There, an entity in
     * the air keeps its velocity: vanilla's air drag (x0.91 per tick sideways, x0.98 up and down)
     * otherwise bled a player's orbital speed away within seconds of stepping off a ship, so they
     * fell (Nov 27 log: 46 -> 22 m/s in 5 s, then down to the ground). Same rule on server and client
     * (players move client-side).
     */
    public static boolean vacuum(net.minecraft.world.level.Level level, double y) {
        if (com.spacemod.space.SpaceBubbles.isSpace(level)) return true;
        return Planets.round(level.dimension()) != null && y > Flight.atmosphereTop(level);
    }

    /** No drag while airborne in vacuum; normal friction on the ground (walking on a deck). */
    public static void applyDrag(LivingEntity e) {
        // creative flight keeps its own drag: without it flight speed kept building in vacuum
        // (Nov 29: 110 m/s at a constant height over the Moon)
        boolean flying = e instanceof net.minecraft.world.entity.player.Player pl && pl.getAbilities().flying;
        boolean free = vacuum(e.level(), e.getY()) && !e.onGround() && !e.isFallFlying() && !flying;
        if (e.shouldDiscardFriction() != free) e.setDiscardFriction(free);
        // Sable gives an entity leaving a moving ship the ship's motion as a separate "inherited
        // velocity" that it bleeds off by 1% a tick (the slow slowdown seen Nov 27). In vacuum, hand
        // it over to the entity's own velocity once, so it is kept and not counted twice.
        if (free && Sable.HELPER.getTrackingSubLevel(e) == null
                && e instanceof dev.ryanhcode.sable.mixinterface.entity.entity_sublevel_collision.LivingEntityMovementExtension ext) {
            org.joml.Vector3d iv = ext.sable$getInheritedVelocity();
            if (iv.lengthSquared() > 1e-10 && recentlyShifted(e.level())) {
                // a bubble move or re-centre teleports the ship: Sable reads the jump as ship motion
                // and hands it to whoever stood on it (Nov 27: a 251 m re-centre threw the player off
                // at 247 m/s). Nothing really moved, so drop it.
                if (e.level().isClientSide) SpaceMod.LOGGER.info("[gravity] client: ignored {} m/s of inherited velocity right after a frame shift",
                        String.format("%.1f", Math.sqrt(iv.lengthSquared()) * 20));
                iv.zero();
            } else if (iv.lengthSquared() > 1e-10) {
                e.setDeltaMovement(e.getDeltaMovement().add(iv.x, iv.y, iv.z));
                if (e.level().isClientSide) SpaceMod.LOGGER.info("[gravity] client: left a ship in vacuum: kept its velocity {} {} {} m/s",
                        String.format("%.2f", iv.x * 20), String.format("%.2f", iv.y * 20), String.format("%.2f", iv.z * 20));
                iv.zero();
            }
        }
    }

    private static long clientShiftAt = Long.MIN_VALUE / 2, serverShiftAt = Long.MIN_VALUE / 2;

    /**
     * Called when a bubble moves or re-centres (server) or its FrameShift arrives (client). The
     * client's ship poses catch up when the next snapshots arrive, so its window is longer.
     */
    public static void frameShifted(net.minecraft.world.level.Level level) {
        if (level.isClientSide) clientShiftAt = level.getGameTime(); else serverShiftAt = level.getGameTime();
    }

    static boolean recentlyShifted(net.minecraft.world.level.Level level) {
        long dt = level.getGameTime() - (level.isClientSide ? clientShiftAt : serverShiftAt);
        return dt >= 0 && dt <= (level.isClientSide ? 20 : 3);
    }

    private static final Map<Entity, long[]> DECK = new WeakHashMap<>(); // {last tick on a deck, 1 if it left by jumping}

    /**
     * Boots: standing on a ship's deck, or up to 1.5 s after jumping off one (so a jump comes back
     * down). Not when stepping off an edge: falling along the hull with boots on gave a 3.4 m/s
     * downward drift that then never stopped (Nov 27).
     */
    public static boolean onShip(Entity e) {
        long now = e.level().getGameTime();
        long[] d = DECK.computeIfAbsent(e, k -> new long[]{-1000, 0});
        boolean tracking = Sable.HELPER.getTrackingSubLevel(e) != null;
        if (tracking && e.onGround()) {
            d[0] = now;
            d[1] = 0;
            return true;
        }
        if (now - d[0] <= 2 && e.getY() - e.yo > 0.05) d[1] = 1; // just left the deck going up: a jump (position: players move client-side)
        return d[1] == 1 && now - d[0] <= 30;
    }

    private static final Map<Entity, Long> LAST_DEBUG = new WeakHashMap<>();

    /**
     * Once a second per player off a seat: what gravity they were given and how they are really
     * moving (to find why a player still fell, Nov 27). Server-side velocity comes from position.
     */
    public static void debug(LivingEntity e, boolean ship, double scale, Vec3 vServer) {
        if (!(e instanceof ServerPlayer p)) return;
        long now = e.level().getGameTime();
        Long last = LAST_DEBUG.get(e);
        if (last != null && now - last < 20) return;
        LAST_DEBUG.put(e, now);
        var tracking = Sable.HELPER.getTrackingSubLevel(e);
        double gb = e.level() instanceof ServerLevel sl ? groundBelow(sl, e) : Double.NaN;
        SpaceMod.LOGGER.info("[gravity] {} in {} at y {} ({} over the ground): on ship {} (tracking {}), scale {} -> attribute {} (normal 0.08), velocity {} {} {} m/s, on ground {}",
                p.getScoreboardName(), e.level().dimension().location().getPath(), String.format("%.1f", e.getY()),
                Double.isNaN(gb) ? "more than " + (int) (NEAR_GROUND + FADE) : String.format("%.1f", e.getY() - gb), ship,
                tracking == null ? "none" : tracking.getUniqueId().toString().substring(0, 8),
                String.format("%.3f", scale), String.format("%.4f", e.getAttributeValue(Attributes.GRAVITY)),
                String.format("%.2f", vServer.x), String.format("%.2f", vServer.y), String.format("%.2f", vServer.z), e.onGround());
    }

    /** Gravity attribute = scale x normal (changes only when it moved by more than 1%). */
    public static void set(LivingEntity living, double scale) {
        AttributeInstance g = living.getAttribute(Attributes.GRAVITY);
        if (g == null) return;
        AttributeModifier cur = g.getModifier(ID);
        double now = cur == null ? 1.0 : 1.0 + cur.amount();
        if (Math.abs(now - scale) < 0.01) return;
        g.removeModifier(ID);
        if (Math.abs(scale - 1.0) > 1e-9) g.addTransientModifier(new AttributeModifier(ID, scale - 1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
    }
}
