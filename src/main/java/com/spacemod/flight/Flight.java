package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.compat.SableAdapter;
import com.spacemod.content.FlightComputerBlockEntity;
import com.spacemod.orbit.AutoBurnControl;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.FlightStep;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Orbit;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.RigidMap;
import com.spacemod.seam.Seam;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.api.physics.PhysicsPipeline;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.physics.config.dimension_physics.DimensionPhysicsData;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Orbital flight for Sable ships that carry a Flight Computer ("spacecraft") on round planets.
 *
 * <ul>
 * <li>Physics mode (default): before every Sable substep, {@link FlightStep#step} adds what turns
 *     Sable's flat 11 m/s^2 into inverse-square gravity on a curved, rotating planet. Above the
 *     atmosphere the attitude is kept fixed in space (blended in over the top 100 m of the
 *     atmosphere; below, it is held against the ground) and Sable's universal drag is cancelled.</li>
 * <li>Rails: coasting above the atmosphere (no thrust for 1 s, one-body ship), the ship follows
 *     its exact Kepler orbit ({@link FlightStep#rails}); it drops back to physics on thrust, in
 *     the atmosphere, or if something knocks it off (more than 2 m).</li>
 * <li>Saving: on entering rails the orbit (inertial state, epoch, attitude) goes into the ship's
 *     Sable user data. When the ship loads again (chunk reload, server restart) it is moved
 *     along its orbit to the current time, or set down where it would have hit the ground.</li>
 * </ul>
 * Time is the world's game time: it only runs while the server runs.
 */
public final class Flight {
    private Flight() {}

    /** One solar day = one Minecraft day (24000 ticks = 1200 s); see Celestial for the sidereal rate. */
    public static final double DAY_SECONDS = com.spacemod.orbit.Celestial.SOLAR_DAY_SECONDS;
    public static final int RAILS_QUIET_TICKS = 20;
    public static final double RAILS_MARGIN = 20.0;
    public static final double RAILS_DEVIATION = 2.0;
    public static final String TAG = "spacemod_flight";
    /** Fastest the frame-turning correction spins a ship (rad/s); bigger jumps are spread out. */
    public static final double MAX_FRAME_TURN_RATE = 2.0;

    private static final Map<ServerSubLevel, Craft> CRAFTS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<String, PlanetFrame> FRAMES = new java.util.concurrent.ConcurrentHashMap<>();

    // ------------------------------------------------------------------ planet

    @Nullable
    public static PlanetFrame frame(Level level) {
        Planet planet = Planets.round(level.dimension());
        if (planet == null) return null;
        double g = gravity(level);
        String key = level.dimension().location() + "/" + planet.circumference() + "/" + g + "/" + level.getSeaLevel();
        // the planet's own sidereal spin: the Overworld's from the day and year, the Moon's tidally
        // locked one (its orbital rate)
        double spin = com.spacemod.orbit.Celestial.spinRate(planet.dimension());
        key += "/" + spin;
        return FRAMES.computeIfAbsent(key, k -> new PlanetFrame(planet.circumference(), g, level.getSeaLevel(), spin));
    }

    /** Sable's gravity for ships here (m/s^2, downwards): the planet's surface gravity. */
    public static double gravity(Level level) {
        return Math.abs(DimensionPhysicsData.getGravity(level).y);
    }

    /**
     * Where the atmosphere ends (world Y): sea level + the planet's air ceiling (Atmosphere,
     * FlightConfig "atmosphere"; for the Overworld by default 257 m, the build limit Y 320 as
     * before). Rails, the inertial attitude, EVA floating and the sky go by it. Airless worlds keep
     * their own rule below.
     */
    public static double atmosphereTop(Level level) {
        com.spacemod.planet.Atmosphere.Air air = com.spacemod.planet.Atmosphere.of(level.dimension());
        if (air.any()) return level.getSeaLevel() + air.ceiling();
        // The Moon has no air: its "top" is just above its highest terrain (relief reaches about
        // 0.06 R above the datum), so orbits, EVA floating, rails and the inertial attitude start
        // there, not at the build limit. Nov 28: stepping off a ship in a low Moon orbit fell,
        // because full gravity and air drag applied below Y 220.
        // the Sun (Nov 30): its crust stands at most about 10 blocks over the lava
        if (Planets.isSun(level.dimension())) return level.getSeaLevel() + 40;
        if (!Planets.hasAir(level.dimension())) {
            Planet moon = Planets.round(level.dimension());
            if (moon != null) return level.getSeaLevel() + 0.06 * moon.radius() + 30;
        }
        return level.getMaxBuildHeight();
    }

    /** Orbital time (s) at a fraction of the current tick. */
    public static double time(Level level, double fraction) {
        return (level.getGameTime() + fraction) / 20.0;
    }

    // ------------------------------------------------------------------ crafts

    public static boolean isSpacecraft(ServerSubLevel ship) {
        for (BlockEntitySubLevelActor a : ship.getPlot().getBlockEntityActors()) {
            if (a instanceof FlightComputerBlockEntity) return true;
        }
        return false;
    }

    private static final java.util.Set<java.util.UUID> REPAIRED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Nov 28 16:38: a ship whose storage chunk never finished loading (the saves that were cut
     * short) showed its blocks but had none of its block entities: Flight Computer, engines and
     * seats were dead and couldn't be broken, though Sable's save still held them. A loaded
     * chunk keeps saved block entities "pending" until it is fully set up; here they are attached
     * by asking for each one (LevelChunk.getBlockEntity promotes a pending one). Once per ship.
     */
    static void repairPlot(ServerSubLevel ship) {
        if (!REPAIRED.add(ship.getUniqueId())) return;
        int chunks = 0, pending = 0, promoted = 0, present = 0;
        try {
            Object loaded = null;
            for (Class<?> k = ship.getPlot().getClass(); k != null && loaded == null; k = k.getSuperclass()) {
                try {
                    java.lang.reflect.Field f = k.getDeclaredField("loadedChunks");
                    f.setAccessible(true);
                    loaded = f.get(ship.getPlot());
                } catch (NoSuchFieldException ignored) {
                }
            }
            Iterable<?> items = loaded instanceof Map<?, ?> m ? m.values() : loaded instanceof Iterable<?> it ? it : List.of();
            for (Object o : items) {
                net.minecraft.world.level.chunk.LevelChunk chunk = o instanceof net.minecraft.world.level.chunk.LevelChunk lc ? lc
                        : o instanceof net.minecraft.server.level.ChunkHolder ch && ch.getLatestChunk() instanceof net.minecraft.world.level.chunk.LevelChunk lc2 ? lc2 : null;
                if (chunk == null) continue;
                chunks++;
                present += chunk.getBlockEntities().size();
                java.lang.reflect.Field pf = net.minecraft.world.level.chunk.ChunkAccess.class.getDeclaredField("pendingBlockEntities");
                pf.setAccessible(true);
                Map<?, ?> pendingMap = (Map<?, ?>) pf.get(chunk);
                List<net.minecraft.core.BlockPos> keys = new ArrayList<>();
                for (Object k : pendingMap.keySet()) if (k instanceof net.minecraft.core.BlockPos bp) keys.add(bp);
                pending += keys.size();
                for (net.minecraft.core.BlockPos bp : keys) if (chunk.getBlockEntity(bp) != null) promoted++;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            SpaceMod.LOGGER.warn("[flight] ship {}: block-entity repair failed: {}", shortId(ship), e.toString());
            return;
        }
        SpaceMod.LOGGER.info("[flight] ship {}: {} storage chunks, {} block entities present, {} pending -> {} attached; now {} actors, spacecraft {}",
                shortId(ship), chunks, present, pending, promoted, com.google.common.collect.Iterables.size(ship.getPlot().getBlockEntityActors()), isSpacecraft(ship));
    }

    @Nullable
    /** Every loaded spacecraft in a level with its craft state (a copy, safe to iterate). */
    public static java.util.List<java.util.Map.Entry<ServerSubLevel, Craft>> craftsIn(ServerLevel level) {
        java.util.List<java.util.Map.Entry<ServerSubLevel, Craft>> out = new java.util.ArrayList<>();
        synchronized (CRAFTS) {
            for (var e : CRAFTS.entrySet()) {
                if (!e.getKey().isRemoved() && e.getKey().getLevel() == level) out.add(java.util.Map.entry(e.getKey(), e.getValue()));
            }
        }
        return out;
    }

    public static Craft craft(SubLevel ship) {
        return ship instanceof ServerSubLevel s ? CRAFTS.get(s) : null;
    }

    /** The spacecraft a player is piloting (sitting on a seat on it) or standing on. */
    @Nullable
    public static ServerSubLevel shipOf(ServerPlayer player) {
        Entity vehicle = player.getVehicle();
        if (vehicle != null) {
            SubLevel s = Sable.HELPER.getContaining(player.level(), vehicle.getX(), vehicle.getZ());
            if (s instanceof ServerSubLevel ss) return ss;
        }
        SubLevel s = Sable.HELPER.getTrackingSubLevel(player);
        return s instanceof ServerSubLevel ss ? ss : null;
    }

    public static boolean isPiloting(ServerPlayer player, ServerSubLevel ship) {
        Entity vehicle = player.getVehicle();
        return vehicle != null && Sable.HELPER.getContaining(player.level(), vehicle.getX(), vehicle.getZ()) == ship;
    }

    /** World altitude (Y) a player is really at: a seat's position is in the ship's plot. */
    public static double worldY(ServerPlayer player) {
        Entity vehicle = player.getVehicle();
        if (vehicle != null && !Seam.foldableZ(vehicle.getZ())) {
            SubLevel s = Sable.HELPER.getContaining(player.level(), vehicle.getX(), vehicle.getZ());
            if (s != null) return s.logicalPose().position().y();
        }
        return player.getY();
    }

    // ------------------------------------------------------------------ physics substeps

    /** ServerSubLevel.prePhysicsTick HEAD, every substep. */
    public static void prePhysics(ServerSubLevel ship, SubLevelPhysicsSystem system, RigidBodyHandle handle, double dt) {
        Craft c = CRAFTS.get(ship);
        if (c == null || handle == null || !handle.isValid()) return;
        ServerLevel level = system.getLevel();
        PlanetFrame pf = frame(level);
        if (pf == null) {
            if (com.spacemod.space.SpaceBubbles.isSpace(level)) spaceDrag(ship, c, system, handle, dt);
            return;
        }
        Vector3dc pos = ship.logicalPose().position();
        if (!Seam.foldableZ(pos.z())) return;
        Vector3d v = handle.getLinearVelocity(new Vector3d());
        double t = time(level, system.getPartialPhysicsTick() - 20.0 * dt);
        Face home = SableAdapter.homeOf(ship, pf.atlas);
        // Sable's universal drag (a flat damping of the world-frame velocity) is cancelled for
        // spacecraft at every height: below the atmosphere its place is taken by real air drag
        // (Atmosphere, added below), so drag is applied exactly once. Its angular part (steering
        // damping) is left alone in the air and cancelled only above it, as before.
        double universal = DimensionPhysicsData.getUniversalDrag(level);
        double damp = pos.y() > atmosphereTop(level) ? universal : 0.0;
        FlightStep.In in = new FlightStep.In(pos.x(), pos.y(), pos.z(), v.x, v.y, v.z, c.bias, home, c.patch, t, dt);
        FlightStep.Out out;
        try {
            if (c.mode == Craft.Mode.RAILS && c.railsState != null) {
                Kepler.State end = Kepler.propagate(pf.mu, c.railsState.r(), c.railsState.v(), t + dt - c.epoch);
                out = FlightStep.rails(pf, in, end, pf.surfaceGravity, universal);
            } else {
                out = FlightStep.step(pf, in, pf.surfaceGravity, universal);
            }
        } catch (RuntimeException e) {
            SpaceMod.LOGGER.warn("[flight] orbit step failed for ship {}: {}", ship.getUniqueId(), e.toString());
            return;
        }
        // Attitude: in space the ship keeps its orientation fixed against the stars while the local
        // horizon turns under it. Low down that would make a hovering craft (or one on the pad)
        // slowly turn against the ground with the planet's spin, so it fades in over the top
        // 100 m of the atmosphere: below that, orientation is held against the ground.
        double blend = Math.max(0.0, Math.min(1.0, (pos.y() - (atmosphereTop(level) - 100.0)) / 100.0));
        // The frame turns smoothly as the ship moves, but jumps where two faces' grids meet (an edge
        // line, up to 30 degrees near corners). Never inject that as one huge spin: queue the
        // turn and apply it at no more than MAX_FRAME_TURN_RATE.
        D3 turn = c.pendingTurn.fma(dt * blend, out.omega());
        double want = turn.length() / dt;
        D3 omega = want <= MAX_FRAME_TURN_RATE ? turn.scale(1.0 / dt) : turn.scale(MAX_FRAME_TURN_RATE / turn.length());
        c.pendingTurn = turn.sub(omega.scale(dt));
        if (FlightConfig.DIAGNOSTICS.get() && out.omega().length() * dt > Math.toRadians(1.0)) {
            SpaceMod.LOGGER.info("[flight probe] ship {}: the local axes turned {} deg in one substep (patch {} -> {}, home {}, at {} {}); spreading it over {} substeps",
                    shortId(ship), String.format("%.2f", Math.toDegrees(out.omega().length() * dt)), c.patch, out.patch(), home,
                    String.format("%.1f", pos.x()), String.format("%.1f", pos.z()), (int) Math.ceil(want / MAX_FRAME_TURN_RATE));
        }
        D3 dw = omega.sub(c.lastOmega).fma(damp * dt, omega);
        D3 drag = airDrag(pf, ship, c, in, t, dt).scale(1.0 + universal * dt); // the engine's damping divides what we add: undo that
        D3 dvAll = out.dv().add(drag);
        handle.addLinearAndAngularVelocity(new Vector3d(dvAll.x(), dvAll.y(), dvAll.z()), new Vector3d(dw.x(), dw.y(), dw.z()));
        if (FlightConfig.DIAGNOSTICS.get()) {
            c.traceSubsteps++;
            c.traceMaxSubDeg = Math.max(c.traceMaxSubDeg, Math.toDegrees(out.omega().length() * dt));
            c.traceFrameTurn = c.traceFrameTurn.fma(dt, out.omega());
            c.traceInjected = c.traceInjected.fma(dt, omega);
        }
        c.patch = out.patch();
        c.bias = out.bias();
        c.lastOmega = omega;
    }

    // ------------------------------------------------------------------ air drag

    /**
     * Air drag over one substep on a planet (Atmosphere): the velocity change, in world-frame
     * coordinates. The air turns with the planet, and the flat world turns with it too, so the air
     * is at rest in the world frame: the drag is along minus the ship's true world-frame velocity
     * (the velocity less FlightStep's bias). Its size comes from the true speed relative to the
     * ground (inertial state through PlanetFrame.surfaceVelocity, so it is right at any altitude
     * and face, not Minecraft's coordinate speed) and the density at the ship's true altitude.
     */
    private static D3 airDrag(PlanetFrame pf, ServerSubLevel ship, Craft c, FlightStep.In in, double t, double dt) {
        c.airDensity = c.airSpeed = c.dragAccel = c.dragArea = 0;
        com.spacemod.planet.Atmosphere.Air air = com.spacemod.planet.Atmosphere.of(ship.getLevel().dimension());
        if (!air.any()) return D3.ZERO;
        D3 b = in.bias() == null ? D3.ZERO : in.bias();
        D3 vf = new D3(in.vx() - b.x(), in.vy() - b.y(), in.vz() - b.z());
        if (vf.length() < 1e-6) return D3.ZERO;
        FlightStep.Now now = FlightStep.now(pf, in);
        double altitude = now.state().r().length() - pf.radius;
        double rho = air.density(altitude);
        c.airDensity = rho;
        if (rho <= 0) return D3.ZERO;
        double speed = pf.surfaceVelocity(now.state().r(), now.state().v(), t).length();
        var box = ship.boundingBox();
        double area = com.spacemod.planet.Atmosphere.frontalArea(box.maxX() - box.minX(), box.maxY() - box.minY(), box.maxZ() - box.minZ(), vf.normalize());
        var mt = ship.getMassTracker();
        double mass = mt == null || mt.isInvalid() ? Double.NaN : mt.getMass();
        double f = com.spacemod.planet.Atmosphere.fraction(rho, area, mass, speed, dt);
        c.airSpeed = speed;
        c.dragArea = area;
        c.dragAccel = com.spacemod.planet.Atmosphere.acceleration(rho, area, mass, speed);
        return vf.scale(-f);
    }

    /**
     * The same drag in the space dimension, for a ship whose bubble orbits a body with air below
     * the hand-off height (by default no body's air reaches that high, so this changes nothing; it
     * keeps drag continuous across a hand-off if a ceiling is set above it). The velocity relative
     * to the air is the ship's velocity about the body less the air's turning with it.
     */
    private static void spaceDrag(ServerSubLevel ship, Craft c, SubLevelPhysicsSystem system, RigidBodyHandle handle, double dt) {
        c.airDensity = c.airSpeed = c.dragAccel = c.dragArea = 0;
        ServerLevel level = system.getLevel();
        Vector3dc pos = ship.logicalPose().position();
        com.spacemod.space.BubbleData.Bubble bb = com.spacemod.space.SpaceBubbles.bubbleAt(com.spacemod.space.BubbleData.get(level), new D3(pos.x(), pos.y(), pos.z()));
        if (bb == null) return;
        com.spacemod.orbit.SolarSystem.Body ref = bb.frame.ref();
        com.spacemod.planet.Atmosphere.Air air = com.spacemod.planet.Atmosphere.of(ref.name);
        if (!air.any()) return;
        double t = bb.time(time(level, system.getPartialPhysicsTick() - 20.0 * dt));
        Vector3d v = handle.getLinearVelocity(new Vector3d());
        com.spacemod.orbit.SolarSystem.State s = bb.frame.fromMC(new D3(pos.x(), pos.y(), pos.z()), new D3(v.x, v.y, v.z), t);
        D3 r = ref.toLocal(s.relR()), vv = ref.toLocal(s.relV());
        // Jupiter (Dec 6): no surface; deep in its clouds the pressure pushes a ship back out
        if (com.spacemod.planet.GasGiant.is(ref)) {
            double hh = r.length() - ref.radius;
            D3 up = r.scale(1.0 / r.length());
            double vr = vv.dot(up), vr2 = com.spacemod.planet.GasGiant.pushedRadialSpeed(hh, vr);
            if (vr2 != vr) {
                D3 dv = up.scale(vr2 - vr);
                vv = vv.add(dv);
                D3 dvMC = com.spacemod.orbit.SpaceBubble.mirror(ref.fromLocal(dv));
                handle.addLinearAndAngularVelocity(new Vector3d(dvMC.x(), dvMC.y(), dvMC.z()), new Vector3d());
                if (level.getGameTime() - c.lastPushTell > 60) {
                    c.lastPushTell = level.getGameTime();
                    tell(ship, String.format("%s's crushing pressure pushes you back out (%.0f m above the cloud tops)", ref.name, hh)); // Saturn too (Dec 6)
                    SpaceMod.LOGGER.info("[" + ref.name.toLowerCase(java.util.Locale.ROOT) + "] ship {} pushed back out at {} m above the cloud tops (radial {} -> {} m/s)", ship.getUniqueId(),
                            String.format("%.0f", hh), String.format("%.2f", vr), String.format("%.2f", vr2));
                }
            }
        }
        double rho = air.density(r.length() - ref.radius);
        c.airDensity = rho;
        if (rho <= 0) return;
        D3 u = vv.sub(new D3(-r.z(), 0, r.x()).scale(ref.spinRate)); // the air turns with the body
        double speed = u.length();
        if (speed < 1e-6) return;
        D3 uMC = com.spacemod.orbit.SpaceBubble.mirror(ref.fromLocal(u.scale(1.0 / speed)));
        var box = ship.boundingBox();
        double area = com.spacemod.planet.Atmosphere.frontalArea(box.maxX() - box.minX(), box.maxY() - box.minY(), box.maxZ() - box.minZ(), uMC);
        var mt = ship.getMassTracker();
        double mass = mt == null || mt.isInvalid() ? Double.NaN : mt.getMass();
        double f = com.spacemod.planet.Atmosphere.fraction(rho, area, mass, speed, dt);
        c.airSpeed = speed;
        c.dragArea = area;
        c.dragAccel = com.spacemod.planet.Atmosphere.acceleration(rho, area, mass, speed);
        D3 dvMC = com.spacemod.orbit.SpaceBubble.mirror(ref.fromLocal(u.scale(-f)));
        handle.addLinearAndAngularVelocity(new Vector3d(dvMC.x(), dvMC.y(), dvMC.z()), new Vector3d());
    }

    /** SableAdapter.cross: the ship was moved across an edge; turn its frame-coordinate bookkeeping. */
    public static void onTeleport(ServerSubLevel ship, RigidMap m) {
        Craft c = CRAFTS.get(ship);
        if (c == null) return;
        c.bias = turn(c.bias, m);
        c.lastOmega = turn(c.lastOmega, m);
        c.pendingTurn = turn(c.pendingTurn, m);
        c.teleportedThisTick = true;
        if (c.mode == Craft.Mode.RAILS) c.railsTeleports++;
    }

    private static D3 turn(D3 v, RigidMap m) {
        return new D3(m.dx(v.x(), v.z()), v.y(), m.dz(v.x(), v.z()));
    }

    // ------------------------------------------------------------------ per tick

    /** SubLevelPhysicsSystem.tick TAIL (after edge crossings). */
    public static void afterTick(SubLevelPhysicsSystem system, SubLevelContainer container) {
        ServerLevel level = system.getLevel();
        PlanetFrame pf = frame(level);
        if (pf == null) {
            if (com.spacemod.space.SpaceBubbles.isSpace(level)) spaceAfterTick(system, container);
            return;
        }
        double t = time(level, 1.0);
        long now = level.getGameTime();
        boolean diag = FlightConfig.DIAGNOSTICS.get();
        SpacecraftRegistry registry = SpacecraftRegistry.get(level.getServer());
        List<ServerSubLevel> ships = new ArrayList<>();
        for (SubLevel sub : container.getAllSubLevels()) {
            if (!sub.isRemoved() && sub instanceof ServerSubLevel s && Seam.foldableZ(s.logicalPose().position().z())) ships.add(s);
        }
        Map<ServerSubLevel, Integer> groupSize = new java.util.IdentityHashMap<>();
        for (List<ServerSubLevel> g : SableAdapter.groups(ships)) for (ServerSubLevel s : g) groupSize.put(s, g.size());
        if (now % 100 == 0) {
            for (ServerPlayer p : level.players()) {
                ServerSubLevel seatShip = shipOf(p);
                if (p.getVehicle() != null && seatShip != null && !ships.contains(seatShip)) {
                    SpaceMod.LOGGER.info("[flight] {} is seated on ship {} but it isn't in the flight loop (at z {}): no navball",
                            p.getGameProfile().getName(), shortId(seatShip), String.format("%.0f", seatShip.logicalPose().position().z()));
                }
            }
        }

        for (ServerSubLevel ship : ships) {
            boolean spacecraft = isSpacecraft(ship);
            Craft c = CRAFTS.get(ship);
            if (!spacecraft) {
                if (now % 100 == 0) {
                    for (ServerPlayer p : level.players()) {
                        if (isPiloting(p, ship)) {
                            SpaceMod.LOGGER.info("[flight] {} is seated on ship {} but no Flight Computer was found among its {} block entities: no navball",
                                    p.getGameProfile().getName(), shortId(ship), com.google.common.collect.Iterables.size(ship.getPlot().getBlockEntityActors()));
                            repairPlot(ship);
                        }
                    }
                }
                if (c != null) {
                    CRAFTS.remove(ship);
                    clearTag(ship);
                    registry.remove(ship.getUniqueId());
                }
                continue;
            }
            if (c == null) {
                c = newCraft(ship);
                CRAFTS.put(ship, c);
            }
            c.groupSize = groupSize.getOrDefault(ship, 1);
            if (!c.restoreChecked) {
                c.restoreChecked = true;
                Recovery.Request rq = Recovery.take(ship.getUniqueId());
                if (rq != null) Recovery.arrive(system, level, pf, ship, c, rq);
                else restore(system, level, pf, ship, c, t);
            }
            Vector3dc pos = ship.logicalPose().position();
            Vector3d v = system.getPipeline().getLinearVelocity(ship, new Vector3d());
            Face home = SableAdapter.homeOf(ship, pf.atlas);
            try {
                c.latest = FlightStep.now(pf, new FlightStep.In(pos.x(), pos.y(), pos.z(), v.x, v.y, v.z, c.bias, home, c.patch, t, 0)).state();
                c.latestTime = t;
            } catch (RuntimeException e) {
                if (now % 100 == 0) SpaceMod.LOGGER.warn("[flight] ship {}: its state couldn't be worked out (no telemetry, no navball): {}", shortId(ship), e.toString());
                continue;
            }
            // high enough: on to the space dimension (queued, done after the tick)
            com.spacemod.space.HandOff.checkPlanet(level, pf, ship, c.latest);
            boolean seated = false;
            for (ServerPlayer p : level.players()) if (isPiloting(p, ship)) { seated = true; break; }
            PilotTickets.update(level, c, pos, now, seated);
            boolean thrusted = c.thrustThisTick;
            if (diag) {
                calibrate(level, pf, ship, c, t);
                probe(level, pf, ship, c, t, thrusted);
                trace(system, ship, c, home, now);
            }

            keepNodeInPlace(pf.mu, com.spacemod.orbit.Celestial.bodyOf(level.dimension()).name, c);
            guidance(pf.mu, FlightStep.frameBasisAt(pf, home, pos.x(), pos.z(), t), ship, c, t, thrusted);
            autoBurn(ship, c, t, false);
            autoLog(ship, c, t);

            if (thrusted) c.quietTicks = 0; else c.quietTicks++;
            c.thrustThisTick = false;
            c.impulseThisTick = 0;
            c.teleportedThisTick = false;
            if (now - c.lastInputTick > 10) {
                c.pitch = c.yaw = c.roll = 0;
            }
            if (c.cycleLeft > 0 && ++c.cycleCounter >= c.cycleTicks) {
                c.cycleCounter = 0;
                c.cycleLeft--;
                c.forcePhysics = !c.forcePhysics;
                SpaceMod.LOGGER.info("[flight probe] ship {}: cycle test {} ({} switches left)", shortId(ship),
                        c.forcePhysics ? "forcing physics mode" : "allowing rails", c.cycleLeft);
                if (c.cycleLeft == 0) c.forcePhysics = false;
            }

            c.modeLastTick = c.mode;
            boolean high = pos.y() > atmosphereTop(level) + RAILS_MARGIN;
            if (c.mode == Craft.Mode.RAILS) {
                Kepler.State expected = Kepler.propagate(pf.mu, c.railsState.r(), c.railsState.v(), t - c.epoch);
                double off = expected.r().sub(c.latest.r()).length();
                c.railsMaxOff = Math.max(c.railsMaxOff, off);
                if (diag && c.railsAttitude != null) {
                    c.railsMaxDrift = Math.max(c.railsMaxDrift, angleDegrees(c.railsAttitude, inertialAttitude(pf, ship, c, t)));
                }
                String why = !high ? "entered the atmosphere (ship centre below Y " + (int) (atmosphereTop(level) + RAILS_MARGIN) + ")"
                        : c.throttle > 0 || c.quietTicks == 0 ? "engines on"
                        : c.forcePhysics ? "cycle test"
                        : off > RAILS_DEVIATION ? String.format("knocked %.1f m off its orbit", off)
                        : c.groupSize > 1 ? "joined to another body" : null;
                if (why != null) leaveRails(ship, c, why, now);
            } else if (high && c.quietTicks >= RAILS_QUIET_TICKS && c.throttle <= 0 && c.groupSize == 1 && !c.forcePhysics) {
                enterRails(level, pf, ship, c, t);
            }

            if (now % 20 == 0 || c.mode != c.modeLastTick) record(registry, level, ship, c, now);
            // off rails, its velocity is kept too (Sable doesn't save it): quitting in physics mode
            // left the ship stopped in mid-air on loading (Nov 28 16:25)
            if (c.mode == Craft.Mode.PHYSICS && now % 10 == 0 && c.latest != null) writePhysicsTag(ship, c, t);
            if (--c.telemetryCountdown <= 0) {
                c.telemetryCountdown = 5;
                FlightNet.sendTelemetry(level, pf, ship, c, t);
            }
        }
        synchronized (CRAFTS) {
            var it = CRAFTS.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                if (!e.getKey().isRemoved() || e.getKey().getLevel() != level) continue;
                // removed without being unloaded first: destroyed or disassembled
                if (!e.getValue().unloaded) registry.remove(e.getKey().getUniqueId());
                PilotTickets.release(level, e.getValue());
                it.remove();
            }
        }
        Recovery.tick(level);
        if (diag) ChunkStats.tick(level);
    }

    static String shortId(SubLevel ship) {
        return ship.getUniqueId().toString().substring(0, 8);
    }

    /** Writes a loaded ship's state into the persistent registry. */
    private static void record(SpacecraftRegistry registry, ServerLevel level, ServerSubLevel ship, Craft c, long now) {
        SpacecraftRegistry.Entry e = registry.getOrCreate(ship.getUniqueId());
        String n = c.shipName.isEmpty() ? ship.getName() : c.shipName;
        e.name = n == null ? "" : n;
        e.dimension = level.dimension().location().toString();
        e.status = "loaded";
        e.lastSeen = now;
        Vector3dc p = ship.logicalPose().position();
        e.x = p.x();
        e.y = p.y();
        e.z = p.z();
        e.holdingChunk = null;
        var ptr = ship.getLastSerializationPointer();
        e.pointerChunk = ptr == null ? null : ptr.chunkPos();
        e.rails = c.mode == Craft.Mode.RAILS && c.railsState != null;
        if (e.rails) {
            e.rx = c.railsState.r().x();
            e.ry = c.railsState.r().y();
            e.rz = c.railsState.r().z();
            e.vx = c.railsState.v().x();
            e.vy = c.railsState.v().y();
            e.vz = c.railsState.v().z();
            e.epoch = c.epoch;
        }
    }

    /** SubLevelHoldingChunkMap.moveToUnloaded: Sable is putting this ship away (it left loaded chunks). */
    public static void onUnload(ServerSubLevel ship, net.minecraft.world.level.ChunkPos holding) {
        Craft c = CRAFTS.get(ship);
        if (c == null) return;
        c.unloaded = true;
        ServerLevel level = ship.getLevel();
        PilotTickets.release(level, c);
        SpacecraftRegistry registry = SpacecraftRegistry.get(level.getServer());
        record(registry, level, ship, c, level.getGameTime());
        SpacecraftRegistry.Entry e = registry.get(ship.getUniqueId());
        e.status = "unloaded";
        e.holdingChunk = holding;
        registry.setDirty();
        SpaceMod.LOGGER.info("[flight] ship {} unloaded by Sable at {} {} {} (held in chunk {} {}), {}", shortId(ship),
                (int) e.x, (int) e.y, (int) e.z, holding.x, holding.z, e.rails ? "coasting: its orbit is kept in the spacecraft registry" : "in physics mode: it stays where it is");
    }

    // ------------------------------------------------------------------ diagnostics

    /**
     * Per tick: the ship's thrust axis, mass and acceleration; the delta-v applied towards the
     * maneuver node; and the attitude-hold target as a world direction for the Flight Computer.
     */
    /**
     * m: the inertial frame's view of Minecraft's axes at the ship (inertial = m[0] wx + m[1] wy - m[2] wz):
     * the planet frame's basis on a round planet, the reference body's axes in space.
     */
    private static void guidance(double mu, D3[] m, ServerSubLevel ship, Craft c, double t, boolean thrusted) {
        int engines = 0, wheels = 0;
        c.shipName = "";
        double ax = 0, ay = 0, az = 0, fuelW = 0, fuelUseW = 0;
        for (BlockEntitySubLevelActor a : ship.getPlot().getBlockEntityActors()) {
            if (a instanceof FlightComputerBlockEntity fc && !fc.shipName().isEmpty()
                    && (c.shipName.isEmpty() || fc.shipName().compareTo(c.shipName) < 0)) c.shipName = fc.shipName();
            // complete Thrusters (Dec 2), each by its share of thrust
            if (a instanceof com.spacemod.content.ReactionWheelBlockEntity) wheels++;
            if (a instanceof com.spacemod.content.Engine e && e.ready()) {
                engines++;
                double[] p = e.push(); // leaning with a gimbal (Dec 11)
                // each by its own strength here (Thruster tiers, Dec 10: better ones keep more in vacuum)
                double k = e.thrustFactor() * thrustScale(ship.getLevel(), ship.logicalPose().position().y(), e.spaceFactor());
                ax += p[0] * k;
                ay += p[1] * k;
                az += p[2] * k;
                fuelW += k;
                fuelUseW += k * e.fuelUse();
            }
        }
        c.engines = engines;
        c.wheels = wheels;
        c.fuelFactor = fuelW > 0 ? fuelUseW / fuelW : 1.0; // thrust-weighted fuel use, for the delta-v left (Dec 11)
        D3 axis = new D3(ax, ay, az);
        c.thrustLocal = axis.length() > 1e-9 ? axis.normalize() : null;
        var mt = ship.getMassTracker();
        c.mass = mt == null || mt.isInvalid() ? Double.NaN : mt.getMass();
        // Account for this step's drains and any refills before deciding if a burn can run.
        Fuel.tick(ship.getLevel(), ship, c);
        // net thrust (engines pointing different ways partly cancel)
        double thrust = axis.length() * FlightConfig.ENGINE_THRUST.get(); // each engine's strength here is in the axis already
        c.maxAccel = c.mass > 0 ? thrust / c.mass : 0.0;
        if (!c.hasFuel) c.maxAccel = 0.0; // out of Rocket Fuel: the engines can't fire (Dec 11)

        // applied delta-v: this tick's velocity change beyond a free coast from the previous tick
        c.burnAssist = 0;
        if (c.nodeActive && thrusted && c.guidePrev != null && Math.abs(t - c.guidePrevTime - 0.05) < 1e-6) {
            D3 coast = Kepler.propagate(mu, c.guidePrev.r(), c.guidePrev.v(), t - c.guidePrevTime).v();
            D3 measured = c.latest.v().sub(coast);
            c.nodeApplied = c.nodeApplied.add(measured);
            // During descent, drag can add upward velocity even on the final powered tick.
            if (c.autoBurning && c.headingInertial != null && c.mass > 0)
                c.burnAssist = AutoBurnControl.assist(measured.dot(c.headingInertial),
                        c.impulseThisTick / c.mass, c.dragAccel);
        }
        c.guidePrev = c.latest;
        c.guidePrevTime = t;
        // Manual burns finish on crossing the target. Automatic burns can turn and correct.
        if (c.nodeActive) {
            D3 rem = c.nodeDv.sub(c.nodeApplied);
            boolean done = c.autoBurn ? AutoBurnControl.finished(rem)
                    : c.nodeApplied.length() > 0.05 && (rem.length() < 0.1 || rem.dot(c.nodeDv) <= 0);
            if (done) {
                SpaceMod.LOGGER.info("[flight] ship {}: maneuver done ({} of {} m/s applied, {} m/s off), node removed{}",
                        shortId(ship), String.format("%.2f", c.nodeApplied.length()), String.format("%.2f", c.nodeDv.length()),
                        String.format("%.3f", rem.length()), c.autoBurn ? " (auto burn)" : "");
                if (c.autoBurn) {
                    c.autoDoneDv = c.nodeDv.length();
                    c.autoDoneOff = rem.length();
                    tell(ship, String.format("Auto burn done: %.2f of %.2f m/s (%.3f m/s off).", c.nodeApplied.length(), c.nodeDv.length(), rem.length()));
                    stopAutoBurn(c);
                }
                setNode(mu, c, false, 0, 0, 0, 0);
            }
        }

        // world <-> inertial at the ship: w = M B^T d and d = B M w (see inertialAttitude)
        D3 d = holdTarget(c);
        c.holdWorld = d == null ? null : new D3(d.dot(m[0]), d.dot(m[1]), -d.dot(m[2])).normalize();
        Vector3d[] fcAxes = null;
        for (BlockEntitySubLevelActor a : ship.getPlot().getBlockEntityActors()) {
            if (a instanceof FlightComputerBlockEntity fc) {
                fcAxes = fc.axes();
                break;
            }
        }
        Vector3d local = c.thrustLocal != null ? new Vector3d(c.thrustLocal.x(), c.thrustLocal.y(), c.thrustLocal.z())
                : fcAxes != null ? new Vector3d(fcAxes[0]) : null;
        if (local == null) {
            c.headingInertial = null;
            c.topInertial = null;
            c.holdErrorDeg = Double.NaN;
            return;
        }
        org.joml.Quaterniondc q = ship.logicalPose().orientation();
        Vector3d w = q.transform(new Vector3d(local));
        c.headingInertial = m[0].scale(w.x).add(m[1].scale(w.y)).add(m[2].scale(-w.z)).normalize();
        // the ship's "up" for the navball's roll: the Flight Computer's top, or (when that is the
        // thrust axis, as in a rocket) the side opposite its front
        Vector3d topLocal = new Vector3d(0, 1, 0);
        if (fcAxes != null) {
            topLocal = new Vector3d(fcAxes[1]);
            if (Math.abs(topLocal.dot(local)) > 0.9) topLocal = new Vector3d(fcAxes[0]).negate();
        }
        Vector3d wt = q.transform(topLocal);
        c.topInertial = m[0].scale(wt.x).add(m[1].scale(wt.y)).add(m[2].scale(-wt.z)).normalize();
        c.holdErrorDeg = c.holdWorld == null ? Double.NaN
                : Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (w.x * c.holdWorld.x() + w.y * c.holdWorld.y() + w.z * c.holdWorld.z()) / w.length()))));
    }

    /**
     * Engine thrust multiplier at a ship's height: 1 low in the atmosphere, spaceThrustScale above it,
     * blended over the atmosphere's top 100 m (the same band where attitude starts holding to the stars).
     */
    public static double thrustScale(Level level, double y) {
        return thrustScale(level, y, 1.0);
    }

    /**
     * As thrustScale, for an engine spaceFactor times better than usual in vacuum (a Thruster's tier,
     * Dec 10): its strength there is spaceThrustScale x spaceFactor (never above its strength in air).
     */
    public static double thrustScale(Level level, double y, double spaceFactor) {
        double space = Math.min(1.0, FlightConfig.SPACE_THRUST_SCALE.get() * spaceFactor);
        if (com.spacemod.space.SpaceBubbles.isSpace(level)) return space;
        double blend = Math.max(0.0, Math.min(1.0, (y - (atmosphereTop(level) - 100.0)) / 100.0));
        return 1.0 + (space - 1.0) * blend;
    }

    /** The hold's target direction (inertial, unit), or null. */
    @Nullable
    static D3 holdTarget(Craft c) {
        if (c.hold == Craft.Hold.OFF || c.latest == null) return null;
        if (c.hold == Craft.Hold.MANEUVER) {
            if (!c.nodeActive) return null;
            D3 rem = c.nodeDv.sub(c.nodeApplied);
            // nearly done: keep pointing where the burn was going rather than chasing noise (by hand);
            // the auto burn chases what is left down to its 0.02 finish, trimming the sideways part (Dec 11)
            if (rem.length() < (c.autoBurn ? AutoBurnControl.TOLERANCE : 0.05)) rem = c.nodeDv;
            else if (c.autoBurn && c.nodeDv.length() > 1e-6) {
                // auto burn (Dec 11): while plenty is left along the node, aim past the sideways part
                // (count it twice) so it is cancelled early, while that takes only a small lean; near the
                // end that would take a big turn (it ended 0.032 m/s off with 0.05 sideways left)
                D3 n = c.nodeDv.normalize();
                double al = rem.dot(n);
                D3 side = rem.sub(n.scale(al));
                double sl = side.length();
                if (al > 0 && sl > 1e-9) {
                    double g = Math.max(0.0, Math.min(1.0, (al / sl - 5.0) / 5.0)); // full past 10:1, none under 5:1
                    rem = rem.add(side.scale(g));
                }
            }
            return rem.length() < 1e-6 ? null : rem.normalize();
        }
        if (c.latest.v().length() < 0.5) return null; // no meaningful orbit directions when (nearly) still
        com.spacemod.orbit.Maneuver.Frame f = com.spacemod.orbit.Maneuver.frame(c.latest);
        return switch (c.hold) {
            case PROGRADE -> f.prograde();
            case RETROGRADE -> f.prograde().negate();
            case NORMAL -> f.normal();
            case ANTINORMAL -> f.normal().negate();
            case RADIAL_OUT -> f.radial();
            case RADIAL_IN -> f.radial().negate();
            default -> null;
        };
    }

    /** Set or clear the maneuver node (from a rider's packet). Fixes its inertial delta-v and restarts the applied count. */
    public static void setNode(double mu, Craft c, boolean active, double time, double pro, double nrm, double rad) {
        if (!active || c.latest == null || !(Double.isFinite(time) && Double.isFinite(pro) && Double.isFinite(nrm) && Double.isFinite(rad))) {
            c.nodeActive = false;
            c.nodeDv = D3.ZERO;
            c.nodeApplied = D3.ZERO;
            if (c.hold == Craft.Hold.MANEUVER) c.hold = Craft.Hold.OFF;
            return;
        }
        double lim = 10_000;
        c.nodeActive = true;
        c.nodeTime = time;
        c.nodePro = Math.max(-lim, Math.min(lim, pro));
        c.nodeNrm = Math.max(-lim, Math.min(lim, nrm));
        c.nodeRad = Math.max(-lim, Math.min(lim, rad));
        Kepler.State at = com.spacemod.orbit.Maneuver.atNode(mu, c.latest, time - c.latestTime);
        c.nodeDv = com.spacemod.orbit.Maneuver.dvInertial(at, c.nodePro, c.nodeNrm, c.nodeRad);
        c.nodeDir = at.r().length() > 0 ? at.r().normalize() : null;
        c.nodeMu = mu;
        c.nodeRef = null;
        c.nodeApplied = D3.ZERO;
        c.autoBurning = false; // a new or changed node: the auto burn (if on) waits for it again
    }

    /**
     * Keeps a node that is well ahead at its place on the orbit (NodeLock, Dec 5): its time follows
     * the orbit as the orbit is worked out again each tick, and its inertial delta-v is worked out
     * again there from the same prograde / normal / radial numbers. Not during a burn, not near the
     * node, not after the craft has changed body (another GM).
     */
    static void keepNodeInPlace(double mu, String ref, Craft c) {
        if (!c.nodeActive || c.nodeDir == null || c.latest == null || c.autoBurning || c.nodeApplied.length() > 0.05) return;
        if (c.nodeRef == null) c.nodeRef = ref;
        if (!ref.equals(c.nodeRef) || !(Math.abs(mu - c.nodeMu) <= 1e-6 * Math.abs(c.nodeMu))) return;
        double nt = com.spacemod.orbit.NodeLock.relock(mu, c.latest, c.latestTime, c.nodeTime, c.nodeDir);
        if (!(Math.abs(nt - c.nodeTime) > 1e-3)) return;
        c.nodeTime = nt;
        Kepler.State at = com.spacemod.orbit.Maneuver.atNode(mu, c.latest, nt - c.latestTime);
        c.nodeDv = com.spacemod.orbit.Maneuver.dvInertial(at, c.nodePro, c.nodeNrm, c.nodeRad);
    }

    // ------------------------------------------------------------------ auto burn (Dec 5)

    /** Turned to the node within this before the burn starts (deg); during it, it pauses past AUTO_PAUSE_DEG. */
    private static final double AUTO_START_DEG = 1.5, AUTO_PAUSE_DEG = 6.0, AUTO_TAIL_DEG = 25.0;

    /**
     * Fly the maneuver node: hold the maneuver direction, start half the burn before the node once
     * turned to it, easing off for drag or steering corrections, and give the
     * last tick only what is left, so it ends within 0.02 m/s of the node's delta-v (guidance then
     * removes the node and stopAutoBurn cuts the engines). Throttle keys or another hold switch it off.
     */
    static void autoBurn(ServerSubLevel ship, Craft c, double t, boolean inSpace) {
        if (!c.autoBurn) { c.autoState = 0; return; }
        if (!c.nodeActive) { stopAutoBurn(c); return; }
        if (!(c.maxAccel > 0) || c.thrustLocal == null) {
            tell(ship, "Auto burn off: no engines that can fire.");
            stopAutoBurn(c);
            return;
        }
        c.hold = Craft.Hold.MANEUVER;
        D3 remaining = c.nodeDv.sub(c.nodeApplied);
        double left = remaining.length(), a = c.maxAccel;
        boolean vacuum = inSpace && c.dragAccel == 0 && c.burnAssist == 0;
        double cap = 1;
        if (!c.autoBurning) {
            if (vacuum) cap = AutoBurnControl.openingPulse(c.nodeTime - t, left, a);
            else if (!AutoBurnControl.due(c.nodeTime - t, left, a)) cap = 0;
            if (cap <= 0) { c.throttle = 0; c.autoState = 1; return; }
        }
        double err = c.holdErrorDeg;
        // the tail (what is left under half a second at full thrust, Dec 11): the throttle goes by the part
        // of what is left along where the engine points, and it fires up to AUTO_TAIL_DEG off. Firing that
        // part always shortens what is left, so the sideways remainder from the main burn is trimmed as the
        // ship turns onto it. Pausing past 6 deg instead stalled it: the remainder's direction swings
        // sideways as it shrinks, so it fired a tick, paused a tick, and ended 0.035 m/s off.
        boolean tail = c.autoBurning && left < a * 0.5;
        double limit = !c.autoBurning ? AUTO_START_DEG : tail ? AUTO_TAIL_DEG : AUTO_PAUSE_DEG;
        if (!(Double.isFinite(err) && err < limit)) { c.throttle = 0; c.autoState = 2; return; }
        if (!c.autoBurning) SpaceMod.LOGGER.info("[flight] ship {}: auto burn started, {} m/s at {} m/s^2 (about {} s), {} s from the node",
                shortId(ship), String.format("%.2f", left), String.format("%.2f", a), String.format("%.1f", left / a), String.format("%.1f", c.nodeTime - t));
        if (!c.autoBurning) c.autoStartT = t;
        c.autoBurning = true;
        c.autoState = 3;
        c.throttle = vacuum ? Math.min(cap, AutoBurnControl.vacuumThrottle(remaining, c.headingInertial, a))
                : AutoBurnControl.throttle(remaining, c.headingInertial, a, c.burnAssist);
    }

    /**
     * Diagnostics (Dec 11: the auto burn tipped the Thruster ship): one line a tick while an auto burn
     * is on, at most 120 per burn; only with the server's diagnostics setting on (off by default).
     */
    private static int autoLogLines;
    static void autoLog(ServerSubLevel ship, Craft c, double t) {
        if (!c.autoBurn) { autoLogLines = 0; return; }
        if (!FlightConfig.DIAGNOSTICS.get() || autoLogLines++ >= 120) return;
        D3 rem = c.nodeActive ? c.nodeDv.sub(c.nodeApplied) : D3.ZERO;
        D3 side = c.nodeActive && c.nodeDv.length() > 0 ? rem.sub(c.nodeDv.normalize().scale(rem.dot(c.nodeDv.normalize()))) : D3.ZERO;
        String bell = "";
        for (BlockEntitySubLevelActor act : ship.getPlot().getBlockEntityActors())
            if (act instanceof com.spacemod.content.ThrusterTopBlockEntity top) {
                double[] lv = top.debugLever(), tl = top.debugTilt();
                bell = String.format(" | lever %s | tilt %.2f %.2f %.2f deg", lv == null ? "none" : String.format("%.2f %.2f %.2f", lv[0], lv[1], lv[2]),
                        Math.toDegrees(tl[0]), Math.toDegrees(tl[1]), Math.toDegrees(tl[2]));
                break;
            }
        SpaceMod.LOGGER.info("[auto burn] {} t-node {} | state {} throttle {} | error {} deg | left {} (sideways {}) m/s | turn {} {} {} | thrust axis {} | maxAccel {}{}",
                shortId(ship), String.format("%.2f", t - c.nodeTime), c.autoState, String.format("%.5f", c.throttle),
                String.format("%.1f", c.holdErrorDeg), String.format("%.3f", rem.length()), String.format("%.3f", side.length()),
                String.format("%.2f", c.turnX), String.format("%.2f", c.turnY), String.format("%.2f", c.turnZ),
                c.thrustLocal == null ? "none" : String.format("%.3f %.3f %.3f", c.thrustLocal.x(), c.thrustLocal.y(), c.thrustLocal.z()),
                String.format("%.2f", c.maxAccel), bell);
    }

    static void stopAutoBurn(Craft c) {
        if (c.autoBurn) c.throttle = 0;
        c.autoBurn = false;
        c.autoBurning = false;
        c.autoState = 0;
    }

    /** A chat line to everyone aboard. */
    static void tell(ServerSubLevel ship, String msg) {
        ServerLevel level = ship.getLevel();
        if (level == null) return;
        for (net.minecraft.server.level.ServerPlayer p : level.players())
            if (shipOf(p) == ship) p.displayClientMessage(net.minecraft.network.chat.Component.literal(msg), false);
    }

    /** Mass, thrust and resulting acceleration, once a second while the engines fire. */
    private static void calibrate(ServerLevel level, PlanetFrame pf, ServerSubLevel ship, Craft c, double t) {
        if (c.impulseThisTick <= 0 && c.windowTicks == 0) return;
        if (c.windowTicks == 0) {
            c.windowStart = c.probePrev != null && Math.abs(c.probePrevTime - (t - 0.05)) < 1e-6 ? c.probePrev : c.latest;
            c.windowStartTime = c.windowStart == c.latest ? t : t - 0.05;
            c.windowImpulse = 0;
        }
        c.windowImpulse += c.impulseThisTick;
        c.windowTicks++;
        if (c.windowTicks < 20 && c.impulseThisTick > 0) return;
        double dt = t - c.windowStartTime;
        if (dt > 0.01) {
            var mass = ship.getMassTracker();
            double m = mass == null ? Double.NaN : mass.getMass();
            int engines = 0;
            for (BlockEntitySubLevelActor a : ship.getPlot().getBlockEntityActors()) {
                if (a instanceof com.spacemod.content.Engine e && e.ready()) engines++;
            }
            D3 r0 = c.windowStart.r(), r1 = c.latest.r();
            D3 gAvg = Kepler.gravity(pf.mu, r0).add(Kepler.gravity(pf.mu, r1)).scale(0.5);
            D3 dv = c.latest.v().sub(c.windowStart.v()).scale(1.0 / dt);
            D3 nonGrav = dv.sub(gAvg);
            double thrust = c.windowImpulse / dt;
            double g = pf.mu / r1.lengthSq();
            double alt = r1.length() - pf.radius;
            boolean inAir = ship.logicalPose().position().y() <= atmosphereTop(level);
            SpaceMod.LOGGER.info("[flight calib] ship {}: mass {} | {} engine(s), throttle {}%, configured {} -> applied thrust {} | weight {} (g {} m/s^2 at {} m) -> TWR {} | " +
                            "expected acceleration from thrust {} m/s^2, measured non-gravity acceleration {} m/s^2{} | over {} s",
                    shortId(ship), String.format("%.2f", m), engines, String.format("%.0f", c.throttle * 100),
                    String.format("%.0f", engines * FlightConfig.ENGINE_THRUST.get() * c.throttle * thrustScale(level, ship.logicalPose().position().y())), String.format("%.1f", thrust),
                    String.format("%.1f", m * g), String.format("%.2f", g), String.format("%.0f", alt), String.format("%.2f", thrust / (m * g)),
                    String.format("%.2f", thrust / m), String.format("%.2f", nonGrav.length()),
                    inAir ? " (in the atmosphere: Sable's drag and any ground contact are included)" : "",
                    String.format("%.2f", dt));
        }
        c.windowTicks = 0;
    }

    /**
     * Continuity probe: in each coasting tick above the atmosphere, compare the ship's state with
     * an exact coast from its state one tick earlier. A switch to or from rails, an edge teleport
     * or a change of coordinate patch should not show up here.
     */
    private static void probe(ServerLevel level, PlanetFrame pf, ServerSubLevel ship, Craft c, double t, boolean thrusted) {
        c.lastProbeRot = -1;
        Matrix3d att = inertialAttitude(pf, ship, c, t);
        boolean above = ship.logicalPose().position().y() > atmosphereTop(level);
        boolean steering = c.pitch != 0 || c.yaw != 0 || c.roll != 0;
        // after the pilot lets go, the flight computer brakes the spin (turnAcceleration): that
        // rotation is commanded too, not a discontinuity
        if (steering) c.steerCooldown = 60;
        else if (c.steerCooldown > 0) c.steerCooldown--;
        if (c.probePrev != null && Math.abs(c.probePrevTime - (t - 0.05)) < 1e-6 && !thrusted && above && !steering) {
            Kepler.State expect = Kepler.propagate(pf.mu, c.probePrev.r(), c.probePrev.v(), 0.05);
            double dp = expect.r().sub(c.latest.r()).length();
            double dv = expect.v().sub(c.latest.v()).length();
            double rot = c.probePrevAttitude == null || c.steerCooldown > 0 ? 0 : angleDegrees(c.probePrevAttitude, att);
            int kind = c.mode != c.modeLastTick ? 1 : c.teleportedThisTick ? 2 : c.patch != c.patchLastTick ? 3 : 0;
            c.probe.add(kind, dp, dv, rot);
            c.lastProbeRot = c.probePrevAttitude == null ? 0 : angleDegrees(c.probePrevAttitude, att);
            if (dp > 0.05 || dv > 0.05 || rot > 0.2) {
                SpaceMod.LOGGER.info("[flight probe] ship {}: jump in a coasting tick ({}, {}): position {} m, velocity {} m/s, attitude {} deg | mode {}, patch {} -> {}",
                        shortId(ship), Craft.ProbeStats.KIND[kind], c.modeLastTick + "->" + c.mode,
                        String.format("%.3f", dp), String.format("%.3f", dv), String.format("%.3f", rot), c.mode, c.patchLastTick, c.patch);
            }
            if (c.probe.n[0] + c.probe.n[1] + c.probe.n[2] + c.probe.n[3] >= 200) {
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < 4; k++) {
                    if (c.probe.n[k] == 0) continue;
                    sb.append(String.format(" | %s x%d: position max %.4f mean %.4f m, velocity max %.4f m/s, attitude max %.3f deg",
                            Craft.ProbeStats.KIND[k], c.probe.n[k], c.probe.maxPos[k], c.probe.sumPos[k] / c.probe.n[k], c.probe.maxVel[k], c.probe.maxRot[k]));
                }
                SpaceMod.LOGGER.info("[flight probe] ship {} ({}), last 200 coasting ticks{}", shortId(ship), c.mode, sb);
                c.probe.reset();
            }
        }
        c.probePrev = c.latest;
        c.probePrevTime = t;
        c.probePrevAttitude = att;
        c.patchLastTick = c.patch;
    }

    /**
     * Per-tick attitude trace for 2 s after an edge teleport or a patch change, and while a frame
     * turn is queued: what the frame did, what was injected, what is still queued, how the ship spins.
     */
    private static void trace(SubLevelPhysicsSystem system, ServerSubLevel ship, Craft c, Face home, long now) {
        boolean patchChanged = c.tracePatch != null && c.patch != c.tracePatch;
        c.tracePatch = c.patch;
        if (c.teleportedThisTick || patchChanged) c.traceUntil = now + 40;
        double pending = Math.toDegrees(c.pendingTurn.length());
        if (now <= c.traceUntil || pending > 0.5) {
            Vector3d w = system.getPipeline().getAngularVelocity(ship, new Vector3d());
            Vector3dc p = ship.logicalPose().position();
            SpaceMod.LOGGER.info("[flight trace] ship {}: {}frame turned {} deg over {} substeps (max {} per substep), injected {} deg, queued {} deg | spin {} deg/tick, frame spin {} deg/tick | home {}, patch {}, at {} {} | probe attitude {} deg",
                    shortId(ship), c.teleportedThisTick ? "EDGE TELEPORT, " : patchChanged ? "PATCH CHANGE, " : "",
                    String.format("%.3f", Math.toDegrees(c.traceFrameTurn.length())), c.traceSubsteps, String.format("%.3f", c.traceMaxSubDeg),
                    String.format("%.3f", Math.toDegrees(c.traceInjected.length())), String.format("%.3f", pending),
                    String.format("%.3f", Math.toDegrees(w.length() * 0.05)), String.format("%.3f", Math.toDegrees(c.lastOmega.length() * 0.05)),
                    home, c.patch, String.format("%.1f", p.x()), String.format("%.1f", p.z()),
                    c.lastProbeRot < 0 ? "-" : String.format("%.3f", c.lastProbeRot));
        }
        c.traceSubsteps = 0;
        c.traceMaxSubDeg = 0;
        c.traceFrameTurn = D3.ZERO;
        c.traceInjected = D3.ZERO;
    }

    static double angleDegrees(Matrix3d a, Matrix3d b) {
        Matrix3d r = new Matrix3d(a).transpose().mul(b);
        double cos = Math.max(-1, Math.min(1, (r.m00 + r.m11 + r.m22 - 1) / 2));
        return Math.toDegrees(Math.acos(cos));
    }

    // ------------------------------------------------------------------ rails and saving

    private static void enterRails(ServerLevel level, PlanetFrame pf, ServerSubLevel ship, Craft c, double t) {
        c.mode = Craft.Mode.RAILS;
        c.railsState = c.latest;
        c.epoch = t;
        c.railsSince = level.getGameTime();
        c.railsMaxOff = 0;
        c.railsMaxDrift = 0;
        c.railsTeleports = 0;
        c.railsAttitude = inertialAttitude(pf, ship, c, t);
        writeTag(pf, ship, c, t);
        Orbit o = Orbit.of(pf.mu, c.railsState);
        SpaceMod.LOGGER.info("[flight] ship {} coasting on rails: Pe {} m, Ap {} m, e {}", ship.getUniqueId(),
                String.format("%.1f", o.rp - pf.radius), o.closed() ? String.format("%.1f", o.ra - pf.radius) : "escape", String.format("%.4f", o.e));
    }

    private static void leaveRails(ServerSubLevel ship, Craft c, String why, long now) {
        c.mode = Craft.Mode.PHYSICS;
        c.railsState = null;
        clearTag(ship);
        SpaceMod.LOGGER.info("[flight] ship {} off rails: {} | on rails {} s, {} edge teleports, worst distance from the exact orbit {} m, attitude drift {} deg",
                ship.getUniqueId(), why, String.format("%.1f", (now - c.railsSince) / 20.0), c.railsTeleports,
                String.format("%.4f", c.railsMaxOff), String.format("%.3f", c.railsMaxDrift));
    }

    /** The ship's attitude in inertial space (from its frame orientation). */
    static Matrix3d inertialAttitude(PlanetFrame pf, ServerSubLevel ship, Craft c, double t) {
        Vector3dc pos = ship.logicalPose().position();
        Face home = SableAdapter.homeOf(ship, pf.atlas);
        D3[] m = FlightStep.frameBasisAt(pf, home, pos.x(), pos.z(), t);
        Matrix3d basis = new Matrix3d(m[0].x(), m[0].y(), m[0].z(), m[1].x(), m[1].y(), m[1].z(), m[2].x(), m[2].y(), m[2].z());
        Matrix3d world = new Matrix3d().set(ship.logicalPose().orientation());
        // B M O M (see FlightStep.mirrorRate): a proper rotation, fixed while the ship holds still in space
        Matrix3d mirror = new Matrix3d().scaling(1, 1, -1);
        return basis.mul(mirror, new Matrix3d()).mul(world).mul(mirror);
    }

    /** Physics mode: the latest inertial state, so loading can give the ship its velocity back. */
    private static void writePhysicsTag(ServerSubLevel ship, Craft c, double t) {
        CompoundTag root = ship.getUserDataTag();
        root = root == null ? new CompoundTag() : root.copy();
        CompoundTag f = new CompoundTag();
        f.putString("mode", "physics");
        D3 r = c.latest.r(), v = c.latest.v();
        f.putDouble("rx", r.x());
        f.putDouble("ry", r.y());
        f.putDouble("rz", r.z());
        f.putDouble("vx", v.x());
        f.putDouble("vy", v.y());
        f.putDouble("vz", v.z());
        f.putDouble("epoch", c.latestTime);
        root.put(TAG, f);
        ship.setUserDataTag(root);
    }

    private static void writeTag(PlanetFrame pf, ServerSubLevel ship, Craft c, double t) {
        CompoundTag root = ship.getUserDataTag();
        root = root == null ? new CompoundTag() : root.copy();
        CompoundTag f = new CompoundTag();
        f.putString("mode", "rails");
        D3 r = c.railsState.r(), v = c.railsState.v();
        f.putDouble("rx", r.x());
        f.putDouble("ry", r.y());
        f.putDouble("rz", r.z());
        f.putDouble("vx", v.x());
        f.putDouble("vy", v.y());
        f.putDouble("vz", v.z());
        f.putDouble("epoch", c.epoch);
        Quaterniond q = new Quaterniond().setFromNormalized(inertialAttitude(pf, ship, c, t));
        f.putDouble("qw", q.w);
        f.putDouble("qx", q.x);
        f.putDouble("qy", q.y);
        f.putDouble("qz", q.z);
        root.put(TAG, f);
        ship.setUserDataTag(root);
    }

    /**
     * Control state carried across a hand-off. A dimension move gives the ship a new Sable object,
     * and with it a new Craft: the attitude hold, throttle and maneuver node were lost (Nov 28:
     * prograde hold went back to none at each transition). HandOff stores the old Craft by ship id
     * just before the move; the new one copies its controls when it is made.
     */
    private static final Map<java.util.UUID, Craft> CARRIED = new java.util.concurrent.ConcurrentHashMap<>();

    public static void carryControls(ServerSubLevel ship) {
        Craft c = CRAFTS.get(ship);
        if (c != null) CARRIED.put(ship.getUniqueId(), c);
    }

    private static Craft newCraft(ServerSubLevel ship) {
        Craft c = new Craft();
        Craft old = CARRIED.remove(ship.getUniqueId());
        if (old != null) {
            c.hold = old.hold;
            c.throttle = old.throttle;
            c.pilot = old.pilot;
            c.nodeActive = old.nodeActive;
            c.nodeTime = old.nodeTime;
            c.nodePro = old.nodePro;
            c.nodeNrm = old.nodeNrm;
            c.nodeRad = old.nodeRad;
            c.nodeDv = old.nodeDv;       // inertial: the same body's frame on both sides
            c.nodeDir = old.nodeDir;
            c.nodeMu = old.nodeMu;
            c.nodeRef = old.nodeRef;
            c.nodeApplied = old.nodeApplied;
            SpaceMod.LOGGER.info("[flight] ship {}: controls carried over (hold {}, throttle {}, node {})", shortId(ship),
                    c.hold, String.format("%.2f", c.throttle), c.nodeActive ? "on" : "off");
        }
        return c;
    }

    /** A ship leaving the dimension (HandOff): drop its saved rails/physics state so it isn't restored on arrival. */
    public static void forgetTag(ServerSubLevel ship) {
        clearTag(ship);
    }

    /** A loaded spacecraft's latest inertial state in its planet frame, the time it is for, and its inertial attitude. */
    public record Snapshot(Kepler.State state, double t, Matrix3d attitude) {}

    @Nullable
    public static Snapshot snapshot(ServerLevel level, ServerSubLevel ship) {
        Craft c = CRAFTS.get(ship);
        PlanetFrame pf = frame(level);
        if (c == null || c.latest == null || pf == null) return null;
        return new Snapshot(c.latest, c.latestTime, inertialAttitude(pf, ship, c, c.latestTime));
    }

    static void clearTag(ServerSubLevel ship) {
        CompoundTag root = ship.getUserDataTag();
        if (root == null || !root.contains(TAG)) return;
        root = root.copy();
        root.remove(TAG);
        ship.setUserDataTag(root);
    }

    /** A ship just loaded: if it was coasting, move it along its orbit to now. */
    private static void restore(SubLevelPhysicsSystem system, ServerLevel level, PlanetFrame pf, ServerSubLevel ship, Craft c, double t) {
        CompoundTag root = ship.getUserDataTag();
        if (root == null || !root.contains(TAG)) return;
        CompoundTag f = root.getCompound(TAG);
        if ("physics".equals(f.getString("mode"))) {
            restorePhysics(system, level, pf, ship, f, t);
            return;
        }
        if (!"rails".equals(f.getString("mode"))) return;
        Kepler.State saved = new Kepler.State(new D3(f.getDouble("rx"), f.getDouble("ry"), f.getDouble("rz")),
                new D3(f.getDouble("vx"), f.getDouble("vy"), f.getDouble("vz")));
        double epoch = f.getDouble("epoch");
        Quaterniond qIn = new Quaterniond(f.getDouble("qx"), f.getDouble("qy"), f.getDouble("qz"), f.getDouble("qw"));
        double elapsed = t - epoch;
        Orbit o = Orbit.of(pf.mu, saved);
        Orbit.Impact hit = o.impact(pf.radius);
        if (hit != null && hit.time() <= elapsed) {
            // it came down while nobody was here: set it on the ground where it hit
            D3 bf = pf.bodyFixed(hit.position(), epoch + hit.time());
            Face face = pf.faceOf(bf.normalize());
            com.spacemod.planet.CubeSphere.V3 d = new com.spacemod.planet.CubeSphere.V3(bf.x(), bf.y(), bf.z());
            double x = pf.sphere.x(face, d), z = pf.sphere.z(face, d);
            level.getChunk((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
            double y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(x), (int) Math.floor(z)) + 3;
            place(system, ship, new Vector3d(x, y, z), ship.logicalPose().orientation(), new Vector3d());
            SableAdapter.setHome(ship, face);
            c.mode = Craft.Mode.PHYSICS;
            clearTag(ship);
            SpaceMod.LOGGER.info("[flight] ship {} came down {} s after it was last loaded; set down at {} {} {}",
                    ship.getUniqueId(), String.format("%.1f", hit.time()), (int) x, (int) y, (int) z);
            return;
        }
        Kepler.State now = Kepler.propagate(pf.mu, saved.r(), saved.v(), elapsed);
        PlanetFrame.Local l = pf.fromInertial(now.r(), now.v(), t, null);
        D3[] m = FlightStep.frameBasis(pf, l.face(), RigidMap.IDENTITY, l.x(), l.z(), t);
        Matrix3d basis = new Matrix3d(m[0].x(), m[0].y(), m[0].z(), m[1].x(), m[1].y(), m[1].z(), m[2].x(), m[2].y(), m[2].z());
        // inverse of inertialAttitude: O = M B^T A M
        Matrix3d mirror = new Matrix3d().scaling(1, 1, -1);
        Matrix3d world = new Matrix3d(mirror).mul(basis.transpose(new Matrix3d())).mul(new Matrix3d().set(qIn)).mul(mirror);
        Quaterniond q = new Quaterniond().setFromNormalized(world);
        place(system, ship, new Vector3d(l.x(), l.y(), l.z()), q, new Vector3d(l.vx(), l.vy(), l.vz()));
        SableAdapter.setHome(ship, l.face());
        c.mode = Craft.Mode.RAILS;
        c.railsState = now;
        c.epoch = t;
        c.patch = l.face();
        c.bias = D3.ZERO;
        c.lastOmega = D3.ZERO;
        c.pendingTurn = D3.ZERO;
        writeTag(pf, ship, c, t);
        SpaceMod.LOGGER.info("[flight] ship {} loaded {} s after its orbit was saved; moved along it to {} {} {}",
                ship.getUniqueId(), String.format("%.1f", elapsed), (int) l.x(), (int) l.y(), (int) l.z());
    }

    /**
     * A ship saved in physics mode: Sable keeps where it was but not how fast it was going. Its
     * velocity is put back from the inertial state saved with it (at most half a second old when
     * the world was saved; game time doesn't pass while it's closed). A ship that was unloaded
     * long ago in physics mode (it stays where it is) is left alone.
     */
    private static void restorePhysics(SubLevelPhysicsSystem system, ServerLevel level, PlanetFrame pf, ServerSubLevel ship, CompoundTag f, double t) {
        double elapsed = t - f.getDouble("epoch");
        if (elapsed < -1 || elapsed > 5) return;
        Kepler.State saved = new Kepler.State(new D3(f.getDouble("rx"), f.getDouble("ry"), f.getDouble("rz")),
                new D3(f.getDouble("vx"), f.getDouble("vy"), f.getDouble("vz")));
        Kepler.State now;
        try {
            now = elapsed > 0 ? Kepler.propagate(pf.mu, saved.r(), saved.v(), elapsed) : saved;
        } catch (RuntimeException e) {
            return;
        }
        Face home = SableAdapter.homeOf(ship, pf.atlas);
        PlanetFrame.Local l = pf.fromInertial(now.r(), now.v(), t, home);
        Vector3d vel = new Vector3d(l.vx(), l.vy(), l.vz());
        PhysicsPipeline pipeline = system.getPipeline();
        pipeline.resetVelocity(ship);
        pipeline.addLinearAndAngularVelocity(ship, vel, new Vector3d());
        ship.latestLinearVelocity.set(vel);
        SpaceMod.LOGGER.info("[flight] ship {} loaded in physics mode: velocity {} m/s given back ({} s after it was saved)",
                shortId(ship), String.format("%.1f", vel.length()), String.format("%.1f", elapsed));
    }

    /** Teleports a ship (pose, last pose and velocity), like SableAdapter's edge crossing. */
    static void place(SubLevelPhysicsSystem system, ServerSubLevel ship, Vector3d pos, org.joml.Quaterniondc orientation, Vector3d velocity) {
        Craft placed = CRAFTS.get(ship);
        if (placed != null) {
            placed.probePrev = null; // a placement is not a coast: don't compare across it
            placed.probePrevAttitude = null;
        }
        PhysicsPipeline pipeline = system.getPipeline();
        Quaterniond q = new Quaterniond(orientation);
        pipeline.teleport(ship, pos, q);
        pipeline.resetVelocity(ship);
        pipeline.addLinearAndAngularVelocity(ship, velocity, new Vector3d());
        Pose3d pose = ship.logicalPose();
        pose.position().set(pos);
        pose.orientation().set(q);
        Pose3d last = (Pose3d) ship.lastPose();
        last.position().set(pos);
        last.orientation().set(q);
        ship.latestLinearVelocity.set(velocity);
        ship.latestAngularVelocity.set(0, 0, 0);
        ship.updateBoundingBox();
        ship.forceUpdateGlobalBounds();
    }

    // ------------------------------------------------------------------ commands / debug

    /** Puts a ship into a circular orbit at an altitude above sea level, heading east, right where it is. */
    public static String setCircular(SubLevelPhysicsSystem system, ServerSubLevel ship, double altitude, double headingDeg) {
        ServerLevel level = system.getLevel();
        PlanetFrame pf = frame(level);
        if (pf == null) return "This dimension isn't a round planet.";
        Craft c = CRAFTS.get(ship);
        if (c == null) return "That ship has no Flight Computer.";
        double t = time(level, 1.0);
        Vector3dc pos = ship.logicalPose().position();
        Face home = SableAdapter.homeOf(ship, pf.atlas);
        FlightStep.Now now = FlightStep.now(pf, new FlightStep.In(pos.x(), pos.y(), pos.z(), 0, 0, 0, home, c.patch, t, 0));
        D3 up = now.state().r().normalize();
        D3 east = new D3(0, 1, 0).cross(up).normalize().negate(); // longitude grows along -(Y x up)
        if (east.lengthSq() < 0.5) east = new D3(1, 0, 0);
        double r = pf.radius + altitude;
        D3 rr = up.scale(r);
        D3 north = east.cross(up).normalize();
        double h = Math.toRadians(headingDeg);
        D3 v = east.scale(Math.cos(h)).add(north.scale(Math.sin(h))).scale(Math.sqrt(pf.mu / r));
        PlanetFrame.Local l = pf.fromInertial(rr, v, t, null);
        place(system, ship, new Vector3d(l.x(), l.y(), l.z()), ship.logicalPose().orientation(), new Vector3d(l.vx(), l.vy(), l.vz()));
        SableAdapter.setHome(ship, l.face());
        c.patch = l.face();
        c.bias = D3.ZERO;
        c.mode = Craft.Mode.PHYSICS;
        c.throttle = 0;
        c.quietTicks = RAILS_QUIET_TICKS;
        Orbit o = Orbit.of(pf.mu, rr, v);
        return String.format("Placed in a circular orbit %.0f m up (Y %.0f): %.1f m/s, one orbit every %.1f s.", altitude, l.y(), v.length(), o.period());
    }

    public static String describe(ServerSubLevel ship) {
        Craft c = CRAFTS.get(ship);
        PlanetFrame pf = frame(ship.getLevel());
        if (c == null || pf == null || c.latest == null) return "Not a spacecraft (no Flight Computer), or not on a round planet.";
        Orbit o = Orbit.of(pf.mu, c.latest);
        Orbit.Impact hit = o.impact(pf.radius);
        return String.format("%s, throttle %.0f%% | r %.1f m (alt %.1f) | orbital %.2f m/s, surface %.2f m/s | Pe %.1f m, Ap %s | e %.4f, T %s%s",
                c.mode, c.throttle * 100, c.latest.r().length(), c.latest.r().length() - pf.radius,
                c.latest.v().length(), pf.surfaceVelocity(c.latest.r(), c.latest.v(), c.latestTime).length(),
                o.rp - pf.radius, o.closed() ? String.format("%.1f m", o.ra - pf.radius) : "escape", o.e,
                o.closed() ? String.format("%.1f s", o.period()) : "-",
                hit == null ? "" : String.format(" | IMPACT in %.1f s", hit.time()));
    }

    // ------------------------------------------------------------------ the space dimension

    /**
     * Spacecraft in the space dimension: piloting, throttle, attitude holds, maneuver nodes and the
     * HUD, in the frame of the ship's bubble. The orbit shown is relative to the bubble's reference
     * body, in that body's inertial axes (the same as on the planet for the Overworld), so the
     * navball, holds and orbit readouts work as on the planet. No rails here: the bubbles coast
     * unloaded ships on their anchors.
     */
    private static void spaceAfterTick(SubLevelPhysicsSystem system, SubLevelContainer container) {
        ServerLevel level = system.getLevel();
        double tWorld = time(level, 1.0);
        long now = level.getGameTime();
        com.spacemod.space.BubbleData data = com.spacemod.space.BubbleData.get(level);
        for (SubLevel sub : container.getAllSubLevels()) {
            if (sub.isRemoved() || !(sub instanceof ServerSubLevel ship)) continue;
            if (!isSpacecraft(ship)) { CRAFTS.remove(ship); continue; }
            Craft c = CRAFTS.get(ship);
            if (c == null) { c = newCraft(ship); c.restoreChecked = true; CRAFTS.put(ship, c); }
            Vector3dc pos = ship.logicalPose().position();
            com.spacemod.space.BubbleData.Bubble b = com.spacemod.space.SpaceBubbles.bubbleAt(data, new D3(pos.x(), pos.y(), pos.z()));
            if (b == null) continue;
            double t = b.time(tWorld); // the bubble's clock (time warp)
            Vector3d v = system.getPipeline().getLinearVelocity(ship, new Vector3d());
            if (thrustedLast(c) && b.warping()) com.spacemod.space.TimeWarp.stop(level, b, "engines fired");
            com.spacemod.orbit.SolarSystem.State s = b.frame.fromMC(new D3(pos.x(), pos.y(), pos.z()), new D3(v.x, v.y, v.z), t);
            com.spacemod.orbit.SolarSystem.Body ref = s.ref();
            c.latest = new Kepler.State(ref.toLocal(s.relR()), ref.toLocal(s.relV()));
            c.spaceRef = ref.name;
            c.latestTime = t;
            boolean seated = false;
            for (ServerPlayer p : level.players()) if (isPiloting(p, ship)) { seated = true; break; }
            PilotTickets.update(level, c, pos, now, seated);
            boolean thrusted = c.thrustThisTick;
            D3[] m = {ref.toLocal(new D3(1, 0, 0)), ref.toLocal(new D3(0, 1, 0)), ref.toLocal(new D3(0, 0, 1))};
            keepNodeInPlace(ref.mu, ref.name, c);
            guidance(ref.mu, m, ship, c, t, thrusted);
            autoBurn(ship, c, t, true);
            autoLog(ship, c, t);
            if (thrusted) c.quietTicks = 0; else c.quietTicks++;
            c.thrustThisTick = false;
            c.impulseThisTick = 0;
            c.teleportedThisTick = false;
            if (now - c.lastInputTick > 10) c.pitch = c.yaw = c.roll = 0;
            c.mode = Craft.Mode.PHYSICS;
            if (--c.telemetryCountdown <= 0) {
                c.telemetryCountdown = 5;
                D3 r = c.latest.r(), vel = c.latest.v();
                D3 surface = vel.sub(new D3(-r.z(), 0, r.x()).scale(ref.spinRate));
                boolean home = ref.name.equals("Overworld");
                Planet ow = Planets.get(Level.OVERWORLD);
                int circumference = home && ow != null && ow.circumference() > 0 ? ow.circumference()
                        : (int) (Math.round(2 * Math.PI * ref.radius / 64.0) * 64);
                com.spacemod.planet.Atmosphere.Air air = com.spacemod.planet.Atmosphere.of(ref.name);
                double datumY = 63, atmTop = air.any() ? datumY + air.ceiling() : datumY;
                FlightNet.sendTelemetry(level, ship, c, t, ref.mu, ref.radius, datumY, ref.spinRate, atmTop, surface.length(), circumference);
            }
        }
        synchronized (CRAFTS) {
            CRAFTS.entrySet().removeIf(e -> e.getKey().isRemoved() && e.getKey().getLevel() == level);
        }
    }

    /** Whether the craft's engines fired this tick (before the tick's bookkeeping clears it). */
    private static boolean thrustedLast(Craft c) {
        return c.thrustThisTick;
    }

    /**
     * Ship clocks (time warp, Nov 30): a ship carried down from a bubble whose clock ran ahead by
     * ahead seconds keeps its place over the ground (HandOff.toPlanet), so in the planet's own
     * time its orbit is turned back about the pole by the planet's spin over those seconds. Its
     * maneuver node goes with it: the same moment over the ground, the delta-v turned the same way.
     */
    public static void collapseCarried(java.util.UUID id, double ahead, double spinRate) {
        Craft c = CARRIED.get(id);
        if (c == null || ahead == 0) return;
        double angle = -spinRate * ahead;
        if (c.nodeActive) {
            c.nodeTime -= ahead;
            c.nodeDv = c.nodeDv.turnY(angle);
            c.nodeApplied = c.nodeApplied.turnY(angle);
            if (c.nodeDir != null) c.nodeDir = c.nodeDir.turnY(angle);
        }
    }

    /** The gravitational parameter a craft's orbit uses: its planet's, or in space its bubble's reference body's. */
    public static double muFor(ServerLevel level, ServerSubLevel ship) {
        PlanetFrame pf = frame(level);
        if (pf != null) return pf.mu;
        if (!com.spacemod.space.SpaceBubbles.isSpace(level)) return Double.NaN;
        Vector3dc pos = ship.logicalPose().position();
        com.spacemod.space.BubbleData.Bubble b = com.spacemod.space.SpaceBubbles.bubbleAt(com.spacemod.space.BubbleData.get(level), new D3(pos.x(), pos.y(), pos.z()));
        return b == null ? Double.NaN : b.frame.anchor().ref().mu;
    }
}
