package com.spacemod.space;

import com.spacemod.SpaceMod;
import com.spacemod.orbit.BubblePlanner;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.SpaceBubble;
import dev.egg.dimensionalsable.SubLevelWarper;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Runs the physics bubbles of the space dimension (claude/solar-system-design.md, "Frame
 * management"). Every server tick, in the space dimension:
 *
 *  1. Gather units: each connected ship group (all its bodies, plus players standing on it) and
 *     each loose player, mob or item. Each belongs to the bubble whose slot is within REGION (1 km).
 *     A unit found near no bubble is adopted (a new bubble around it; canonical state from its
 *     last saved state, else a parking orbit), so nothing is ever left without a frame.
 *  2. Re-centre any bubble whose units drifted from its anchor (whole bubble, position only).
 *  3. Plan (BubblePlanner: whole bounds, predicted approach, merge 300 m / split 800 m, vertical
 *     capacity) and move units between bubbles with exact canonical offsets.
 *  4. Gravity: each ship body and loose mob/item gets the tidal term of its bubble (Sable's own
 *     gravity is 0 here, vanilla's is 0 through PlanetGravity).
 *  5. Reference body: switch when the anchor crosses a sphere of influence (nothing moves).
 *  6. Keep ships' chunks loaded and record states for saving.
 *
 * Moves happen inside the space dimension only (teleports, never copies), so a failure cannot
 * duplicate a ship. Clients are told first (FrameShift) so nothing jumps on screen.
 */
public final class SpaceBubbles {
    private SpaceBubbles() {}

    public static final ResourceKey<Level> SPACE = ResourceKey.create(Registries.DIMENSION, SpaceMod.id("space"));
    /**
     * Bubble slots sit close to the space dimension's origin, on a 2,048 m grid (rings round the
     * origin, nearest first), and a bubble owns everything within 1,000 m of its slot.
     *
     * Why so close: Sable's physics engine (Rapier) works in 32-bit floats. At x = 600,000 a float
     * only resolves 0.0625 m, so a body moving less than ~5 m/s didn't move at all (each physics
     * substep rounded back) and faster ones moved in fixed steps: the Nov 27-28 docking tests showed
     * a chaser frozen with 3-5 m/s "velocity", then moving at exactly 5.63 m/s and 11.25 m/s (one
     * and two quanta). Within 4 km of the origin the step is under 0.5 mm. The old layout was a
     * 100 km grid out to 1.6 million blocks.
     */
    public static final double REGION = 1_000, SLOT_GRID = 2_048;
    public static final double PARKING_ALTITUDE = 1000;
    /**
     * Keeps bubble ships' chunks loaded AND ticking (forceTicks): Sable only simulates a ship whose
     * chunk is in the ticking range. Without it an unpiloted ship froze in place after a move while
     * tidal gravity kept adding to its velocity, then flew off when something woke it (Nov 27
     * docking test: the chaser sat still 27 s at 100 m, then left at 3-15 m/s; the "forcefield").
     */
    public static final TicketType<ChunkPos> TICKET = TicketType.create("spacemod_bubble", Comparator.comparingLong(ChunkPos::toLong), 60);

    /** Velocity changes waiting for the body's next physics substep (see kick). */
    private static final Map<ServerSubLevel, Vector3d> KICKS = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * Change a ship's velocity by dv at its next physics substep. Nov 27 docking tests: velocity
     * set on the physics engine between steps (from the server tick) read back fine but the body
     * did not move with it (a 3.4 m/s chaser crept at 0.02 m/s for 27 s), while forces applied
     * inside the step (engines, Flight's orbital gravity on planets) work. So every velocity change
     * from the space code goes in from inside the step, through the body's handle.
     */
    public static void kick(ServerSubLevel body, Vector3d dv) {
        KICKS.merge(body, new Vector3d(dv), (x, y) -> x.add(y));
    }

    /** Called from ServerSubLevelMixin at the start of every physics substep of every body. */
    public static void prePhysics(ServerSubLevel body, dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle handle) {
        if (KICKS.isEmpty() || handle == null || !handle.isValid()) return;
        Vector3d dv = KICKS.remove(body);
        if (dv == null) return;
        Vector3d before = handle.getLinearVelocity(new Vector3d());
        handle.addLinearAndAngularVelocity(dv, new Vector3d());
        if (dv.length() > 0.5 || KICK_LOG.merge(body.getUniqueId(), 1, Integer::sum) <= 3) {
            Vector3d after = handle.getLinearVelocity(new Vector3d());
            SpaceMod.LOGGER.info("[bubbles] kick {}: dv {} {} {} | velocity {} {} {} -> {} {} {}", body.getUniqueId().toString().substring(0, 8),
                    f2(dv.x), f2(dv.y), f2(dv.z), f2(before.x), f2(before.y), f2(before.z), f2(after.x), f2(after.y), f2(after.z));
        }
    }

    private static final Map<UUID, Integer> KICK_LOG = new java.util.concurrent.ConcurrentHashMap<>();
    private static String f2(double v) { return String.format("%.3f", v); }
    private static final double DT = 0.05;

    public static boolean isSpace(Level level) {
        return level.dimension() == SPACE;
    }

    /** A unit this tick. */
    static final class Unit {
        final String id;
        final List<ServerSubLevel> bodies; // empty for an entity
        final Entity entity;               // null for a ship group
        final List<ServerPlayer> standing = new ArrayList<>();
        BubbleData.Bubble bubble;
        D3 lo, hi, vMC;                    // Minecraft bounds and velocity (m/s)
        Unit(String id, List<ServerSubLevel> bodies, Entity entity) { this.id = id; this.bodies = bodies; this.entity = entity; }
        boolean ship() { return entity == null; }
    }

    private static final Map<UUID, Vec3> LAST_POS = new HashMap<>();
    /** This tick's units (TimeWarp reads them between ticks). */
    static List<Unit> lastUnits = List.of();
    private static final Set<String> LOADING = new HashSet<>();
    private static final Map<String, Long> BELOW_WARNED = new HashMap<>();
    private static final List<Runnable> NEXT_TICK = new ArrayList<>();
    public static final List<String> EVENTS = new ArrayList<>();

    static void event(String s) {
        SpaceMod.LOGGER.info("[bubbles] {}", s);
        EVENTS.add(s);
        if (EVENTS.size() > 40) EVENTS.remove(0);
    }

    // ------------------------------------------------------------------ tick

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (level.dimension() != SPACE) {
            followSeated(level);
            return;
        }
        try {
            tick(level);
        } catch (RuntimeException e) {
            SpaceMod.LOGGER.error("[bubbles] tick failed (nothing was moved after the failure)", e);
        }
        // every tick: each player's bubble (slot + anchor), so the client draws the planet, Sun and
        // stars from where it really is (OrbitView), in step with re-centring and body switches
        try {
            BubbleView.sendAll(level, BubbleData.get(level));
        } catch (RuntimeException e) {
            SpaceMod.LOGGER.warn("[bubbles] bubble view not sent: {}", e.toString());
        }
    }

    /** Non-round dimensions other than space: keep seated players' chunk views on their ships. */
    private static void followSeated(ServerLevel level) {
        if (com.spacemod.planet.Planets.round(level.dimension()) != null) return;
        for (ServerPlayer p : level.players()) {
            if (p.getVehicle() != null) ((PlotViewFollower) level.getChunkSource().chunkMap).spacemod$follow(p);
        }
    }

    static void tick(ServerLevel level) {
        lastLevel = level;
        followSeated(level);
        List<Runnable> later = new ArrayList<>(NEXT_TICK);
        NEXT_TICK.clear();
        later.forEach(Runnable::run);

        BubbleData data = BubbleData.get(level);
        double t = com.spacemod.flight.Flight.time(level, 0);
        SolarSystem sys = Celestial.system();
        List<Unit> units = gather(level, data, t);
        lastUnits = units;
        deckGravity(level, units);
        TimeWarp.step(level, data, units, t); // bubbles whose clocks run ahead (time warp)

        // 2. re-centre (whole bubble, position only); then plan next tick
        boolean recentred = false;
        for (BubbleData.Bubble b : new ArrayList<>(data.bubbles.values())) {
            List<Unit> mine = units.stream().filter(u -> u.bubble == b).toList();
            if (mine.isEmpty() || b.warping()) continue; // a warping ship sits on its anchor
            double tb = b.time(t); // this bubble's clock
            D3[] box = canonicalBounds(b, mine, tb, true);
            D3 c = BubblePlanner.recenter(box[0], box[1]);
            SolarSystem.State a0 = b.frame.anchorAt(tb);
            boolean inside = a0.relR().length() < a0.ref().radius;
            if (c == null && inside) {
                D3 mid = box[0].add(box[1]).scale(0.5);
                if (mid.length() > 50.0) c = mid; // only if moving the anchor onto the units really helps
            }
            if (c == null) continue;
            // safety net: a bubble re-centring over and over means something moves its units wrongly
            long tick = level.getGameTime();
            if (tick < b.recenterPausedUntil || tick - b.lastRecenter < 20) continue;
            if (tick - b.recenterWindowStart > 1200) { b.recenterWindowStart = tick; b.recentersInWindow = 0; }
            if (++b.recentersInWindow > 10) {
                b.recenterPausedUntil = tick + 1200;
                event("bubble " + b.id + " re-centred more than 10 times in a minute: re-centring PAUSED for a minute (please report)");
                continue;
            }
            b.lastRecenter = tick;
            // the new anchor moves with the units (their average velocity), so it stays on their orbit.
            // Nov 27: keeping the old anchor velocity put bubble 1's anchor on an orbit through the
            // planet's centre, which later flung it out of the Overworld's SOI.
            SolarSystem.State a = b.frame.anchorAt(tb);
            D3 vAvg = averageVelocity(b, mine, tb);
            if (vAvg.sub(a.v()).length() > 300) { // no unit here moves that fast relative to its frame for real
                event(String.format("bubble %d: units' average velocity %.0f m/s off the frame: ignored, re-centring by position only", b.id, vAvg.sub(a.v()).length()));
                vAvg = a.v();
            }
            D3[] off = b.frame.reanchor(new SolarSystem.State(tb, a.r().add(c), vAvg, a.ref()));
            for (Unit u : mine) move(level, u, off[0], off[1]);
            data.setDirty();
            event(String.format("bubble %d re-centred by %.0f %.0f %.0f m, frame velocity %.2f m/s (%d unit(s))%s", b.id, c.x(), c.y(), c.z(), off[1].length(), mine.size(), inside ? " [anchor was inside " + a.ref().name + "]" : ""));
            recentred = true;
        }

        // 3. plan and move between bubbles
        // bubbles plan among those on the same clock only: a ship ahead in time can't meet one behind
        java.util.TreeSet<Double> clocks = new java.util.TreeSet<>();
        for (Unit u : units) if (!u.bubble.warping()) clocks.add(u.bubble.clock);
        for (double clock : clocks) {
        double tg = t + clock; // the group's clock
        List<Unit> unitsG = units.stream().filter(u -> !u.bubble.warping() && u.bubble.clock == clock).toList();
        if (!recentred && !unitsG.isEmpty()) {
            List<BubblePlanner.Unit> pu = new ArrayList<>();
            for (Unit u : unitsG) {
                D3[] box = canonicalBox(u.bubble.frame, u.lo, u.hi, tg);
                D3 v = u.bubble.frame.anchorAt(tg).v().add(SpaceBubble.mirror(u.vMC));
                pu.add(new BubblePlanner.Unit(u.id, u.bubble.id, box[0], box[1], v, u.ship()));
            }
            // unloaded ships of every bubble take part as "ghosts" (at rest in their frame, where Sable
            // left them): an approaching unit then joins their bubble, and their chunk is loaded so they
            // are real before anything can touch them
            Set<UUID> loaded = new HashSet<>();
            for (Unit u : unitsG) if (u.ship()) for (ServerSubLevel b : u.bodies) loaded.add(b.getUniqueId());
            Map<String, D3> ghostPos = new HashMap<>();
            for (BubbleData.Bubble b : data.bubbles.values()) {
                if (b.clock != clock || b.warping()) continue;
                for (UUID id : b.ships) {
                    if (loaded.contains(id)) continue;
                    BubbleData.ShipState st = data.shipStates.get(id);
                    if (st == null || st.p() == null) continue;
                    D3[] box = canonicalBox(b.frame, st.p().sub(new D3(16, 16, 16)), st.p().add(new D3(16, 16, 16)), tg);
                    pu.add(new BubblePlanner.Unit("ghost:" + id, b.id, box[0], box[1], b.frame.anchorAt(tg).v(), true));
                    ghostPos.put("ghost:" + id, st.p());
                }
            }
            BubblePlanner.Plan plan = BubblePlanner.plan(pu);
            for (BubblePlanner.Cluster c : plan.clusters()) {
                boolean real = c.units().stream().anyMatch(id -> !id.startsWith("ghost:"));
                if (!real) continue;
                for (String id : c.units()) {
                    D3 gp = ghostPos.get(id);
                    if (gp == null) continue;
                    ChunkPos cp = new ChunkPos((int) Math.floor(gp.x()) >> 4, (int) Math.floor(gp.z()) >> 4);
                    level.getChunkSource().addRegionTicket(TICKET, cp, 2, cp, true);
                    if (LOADING.add(id)) event("loading unloaded ship " + id.substring(6, 14) + " (bubble " + c.bubble() + "): a unit is approaching it");
                }
            }
            Map<String, Unit> byId = new HashMap<>();
            for (Unit u : unitsG) byId.put(u.id, u);
            for (BubblePlanner.Cluster c : plan.clusters()) {
                BubbleData.Bubble target = c.bubble() >= 0 ? data.bubbles.get(c.bubble()) : null;
                Unit first = c.units().stream().map(byId::get).filter(java.util.Objects::nonNull).findFirst().orElse(null);
                if (first == null) continue; // only ghosts
                if (target == null) {
                    // a new bubble: anchor at the cluster's centre with its old anchor's velocity (no impulse)
                    SolarSystem.State src = first.bubble.frame.anchorAt(tg);
                    D3 centre = c.lo().add(c.hi()).scale(0.5);
                    D3 vSum = D3.ZERO;
                    int nv = 0;
                    for (BubblePlanner.Unit q : pu) if (c.units().contains(q.id())) { vSum = vSum.add(q.v()); nv++; }
                    target = data.create(freeSlot(data), new SolarSystem.State(tg, centre, vSum.scale(1.0 / Math.max(1, nv)), src.ref()));
                    target.clock = first.bubble.clock; // a split keeps its clock
                    event(String.format("bubble %d created by a split from bubble %d (%d unit(s))", target.id, first.bubble.id, c.units().size()));
                }
                if (c.overCapacity() && !target.overCapacity) event("bubble " + target.id + " is OVER CAPACITY (units within 64 m of each other stacked taller than " + (int) (2 * BubblePlanner.CAP_Y) + " m)");
                target.overCapacity = c.overCapacity();
                for (String id : c.units()) {
                    Unit u = byId.get(id);
                    if (u == null || u.bubble == target) continue; // ghosts stay where they are
                    D3[] off = BubblePlanner.moveOffset(u.bubble.frame, target.frame, tg);
                    event(String.format("%s moved from bubble %d to bubble %d (offset %.0f %.0f %.0f, velocity %.2f m/s in Minecraft)",
                            describe(u), u.bubble.id, target.id, off[0].x(), off[0].y(), off[0].z(), off[1].length()));
                    move(level, u, off[0], off[1]);
                    leave(u.bubble, u);
                    u.bubble = target;
                    join(target, u);
                    data.setDirty();
                }
            }
        }
        }

        // 4. tidal gravity; 6. tickets and states
        SubLevelPhysicsSystem phys = SubLevelPhysicsSystem.get(level);
        long now = level.getGameTime();
        for (Unit u : units) {
            SpaceBubble f = u.bubble.frame;
            double tu = u.bubble.time(t); // the unit's bubble clock
            if (u.ship()) {
                Vector3d lp = u.bodies.get(0).logicalPose().position();
                SolarSystem.State ls = f.fromMC(new D3(lp.x, lp.y, lp.z), u.vMC, tu);
                double alt = ls.relR().length() - ls.ref().radius;
                // low enough over a planet: down into its dimension (queued, done after the tick)
                HandOff.checkSpace(level, u.bodies.get(0), ls); // keeps its tidal gravity while the hand-off is prepared
                if (alt < 0 && now - BELOW_WARNED.getOrDefault(u.id, -10000L) > 600) {
                    BELOW_WARNED.put(u.id, now);
                    event(String.format("%s is %.0f m below %s's surface: nothing stops it in space yet (the hand-off to the planet dimension is not built)", describe(u), -alt, ls.ref().name));
                }
                for (ServerSubLevel body : u.bodies) {
                    if (body.isRemoved()) continue; // removed earlier this tick (split, unload, warp)
                    Vector3d p = body.logicalPose().position();
                    D3 a = f.tidal(new D3(p.x, p.y, p.z), tu);
                    if (phys != null && !u.bubble.warping()) { // warping: the ship sits on its anchor, no tidal pull
                        try {
                            kick(body, new Vector3d(a.x() * DT, a.y() * DT, a.z() * DT));
                        } catch (RuntimeException ex) { // the physics body went away while the sub-level still looks alive
                            if (now - BELOW_WARNED.getOrDefault("gone:" + body.getUniqueId(), -10000L) > 600) {
                                BELOW_WARNED.put("gone:" + body.getUniqueId(), now);
                                event(String.format("%s: a part has no physics body (%s); skipped this tick", describe(u), ex.getMessage()));
                            }
                            continue;
                        }
                    }
                    if (now % 20 == 0) {
                        ChunkPos cp = new ChunkPos((int) Math.floor(p.x) >> 4, (int) Math.floor(p.z) >> 4);
                        // a ship racing through the frame (Nov 27: a bad 2,000 km/s frame velocity) would
                        // leave a trail of loaded chunks (532 region files, 637 MB, minutes to save): don't follow it
                        if (u.vMC.length() < 1000) level.getChunkSource().addRegionTicket(TICKET, cp, 2, cp, true);
                        else if (now - BELOW_WARNED.getOrDefault("fast:" + u.id, -10000L) > 600) {
                            BELOW_WARNED.put("fast:" + u.id, now);
                            event(String.format("%s moves %.0f m/s in its frame: not keeping its chunks loaded", describe(u), u.vMC.length()));
                        }
                        SolarSystem.State s = f.fromMC(new D3(p.x, p.y, p.z), u.vMC, tu);
                        data.shipStates.put(body.getUniqueId(), new BubbleData.ShipState(tu, s.r(), s.v(), s.ref().name, u.bubble.id, new D3(p.x, p.y, p.z)));
                        data.setDirty();
                    }
                }
            } else if (!(u.entity instanceof ServerPlayer)) {
                D3 a = f.tidal(new D3(u.entity.getX(), u.entity.getY(), u.entity.getZ()), tu);
                u.entity.setDeltaMovement(u.entity.getDeltaMovement().add(a.x() * DT / 20, a.y() * DT / 20, a.z() * DT / 20));
            }
            if (!u.ship() && u.vMC != null) giantPushBack(u, f, tu, now);
        }

        // 5. reference body; empty bubbles; keep anchors current
        for (BubbleData.Bubble b : new ArrayList<>(data.bubbles.values())) {
            if (b.entities.removeIf(id -> level.getServer().getPlayerList().getPlayer(id) != null && level.getPlayerByUUID(id) == null)) data.setDirty();
            double tb = b.time(t);
            SolarSystem.State a = b.frame.anchorAt(tb);
            SolarSystem.Body soi = sys.soiAt(a.r(), tb);
            if (soi != a.ref() && soi.name.equals(a.ref().name)) {
                b.frame.rebase(soi, tb); // same body, new system object (the world's size was re-sent): silent
            } else if (soi != a.ref()) {
                b.frame.rebase(soi, tb);
                data.setDirty();
                event(String.format("bubble %d: reference body %s -> %s (nothing moved)", b.id, a.ref().name, soi.name));
            }
            if (now % 200 == 0 || b.warping()) b.frame.advance(tb);
            boolean seen = units.stream().anyMatch(u -> u.bubble == b);
            if (seen) b.emptySince = -1;
            else if (b.ships.isEmpty() && b.entities.isEmpty()) {
                if (b.emptySince < 0) b.emptySince = now;
                else if (now - b.emptySince > 100) { data.remove(b.id); event("bubble " + b.id + " removed (empty)"); }
            }
        }
    }

    /** Average canonical velocity of a bubble's ship units (all units if it has no ship). */
    static D3 averageVelocity(BubbleData.Bubble b, List<Unit> mine, double t) {
        D3 va = b.frame.anchorAt(t).v(), sum = D3.ZERO;
        int n = 0;
        boolean ships = mine.stream().anyMatch(Unit::ship);
        for (Unit u : mine) {
            if (ships && !u.ship()) continue;
            sum = sum.add(va.add(SpaceBubble.mirror(u.vMC)));
            n++;
        }
        return n == 0 ? va : sum.scale(1.0 / n);
    }

    /**
     * Gravity in space: none (the bubble frame is in free fall with everything in it), except
     * "boots" while touching a ship (OrbitalGravity.BOOTS of normal), so players can land, walk and
     * jump on a deck; one step off and they float with the ship (user's choice, Nov 27: float with
     * the ship rather than full deck gravity).
     */
    static void deckGravity(ServerLevel level, List<Unit> units) {
        for (Entity e : level.getAllEntities()) {
            if (!(e instanceof LivingEntity living) || e.getVehicle() != null) continue;
            com.spacemod.flight.OrbitalGravity.applyDrag(living);
            boolean ship = com.spacemod.flight.OrbitalGravity.onShip(e);
            double scale = ship ? com.spacemod.flight.OrbitalGravity.BOOTS : 0.0;
            com.spacemod.flight.OrbitalGravity.set(living, scale);
            Vec3 last = LAST_POS.get(e.getUUID());
            Vec3 vs = last != null && e.position().distanceTo(last) < 30 ? e.position().subtract(last).scale(20) : Vec3.ZERO;
            com.spacemod.flight.OrbitalGravity.debug(living, ship, scale, vs);
        }
    }

    // ------------------------------------------------------------------ units

    static List<Unit> gather(ServerLevel level, BubbleData data, double t) {
        List<Unit> out = new ArrayList<>();
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        SubLevelPhysicsSystem phys = SubLevelPhysicsSystem.get(level);
        Set<SubLevel> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        Map<SubLevel, Unit> unitOf = new java.util.IdentityHashMap<>();
        if (container != null) {
            for (SubLevel s : container.getAllSubLevels()) {
                if (!(s instanceof ServerSubLevel ss) || ss.isRemoved() || seen.contains(ss)) continue;
                List<ServerSubLevel> group = new ArrayList<>(SubLevelWarper.getSubLevelGroup(ss));
                seen.addAll(group);
                group.removeIf(ServerSubLevel::isRemoved); // a removed part still listed in its group (Nov 27 "Body has been removed")
                if (group.isEmpty()) continue;
                Unit u = new Unit("ship:" + group.get(0).getUniqueId(), group, null);
                double[] box = null;
                for (ServerSubLevel b : group) {
                    unitOf.put(b, u);
                    double[] bb = worldBox(b);
                    box = grow(box, bb[0], bb[1], bb[2], bb[3], bb[4], bb[5]);
                }
                u.lo = new D3(box[0], box[1], box[2]);
                u.hi = new D3(box[3], box[4], box[5]);
                Vector3d v = phys != null ? phys.getPipeline().getLinearVelocity(group.get(0), new Vector3d()) : new Vector3d();
                u.vMC = new D3(v.x, v.y, v.z);
                out.add(u);
            }
        }
        for (Entity e : level.getAllEntities()) {
            if (e == null || !e.isAlive()) continue;
            if (!(e instanceof ServerPlayer || e instanceof LivingEntity || e instanceof ItemEntity)) continue;
            if (e.getVehicle() != null) continue; // seated: moves with its seat
            if (container != null && container.inBounds(e.chunkPosition())) continue;
            SubLevel tracking = Sable.HELPER.getTrackingSubLevel(e);
            Unit ship = tracking != null ? unitOf.get(tracking) : null;
            AABB bb = e.getBoundingBox();
            Vec3 last = LAST_POS.put(e.getUUID(), e.position());
            if (ship != null) { // standing on a ship: part of that unit's bounds
                if (e instanceof ServerPlayer sp) ship.standing.add(sp);
                ship.lo = new D3(Math.min(ship.lo.x(), bb.minX), Math.min(ship.lo.y(), bb.minY), Math.min(ship.lo.z(), bb.minZ));
                ship.hi = new D3(Math.max(ship.hi.x(), bb.maxX), Math.max(ship.hi.y(), bb.maxY), Math.max(ship.hi.z(), bb.maxZ));
                continue;
            }
            Unit u = new Unit("entity:" + e.getUUID(), List.of(), e);
            u.lo = new D3(bb.minX, bb.minY, bb.minZ);
            u.hi = new D3(bb.maxX, bb.maxY, bb.maxZ);
            Vec3 step = last != null ? e.position().subtract(last) : null;
            // a jump of more than 30 m in a tick is a teleport, not motion (Nov 27: a 100 km teleport
            // read as 2,000 km/s and became a bubble's frame velocity)
            Vec3 v = e instanceof ServerPlayer && step != null && step.length() < 30 ? step.scale(20) : e.getDeltaMovement().scale(20);
            u.vMC = new D3(v.x, v.y, v.z);
            out.add(u);
        }
        for (java.util.Iterator<Unit> it = out.iterator(); it.hasNext(); ) {
            Unit u = it.next();
            D3 c = u.lo.add(u.hi).scale(0.5);
            u.bubble = bubbleAt(data, c);
            // a dropped item near no bubble (left behind when its bubble emptied: items don't keep a
            // bubble) isn't given a new one in a parking orbit round the Overworld. Dec 6: one at the
            // slot kept for a ship coming up from the Nether got a bubble there, and the ship was
            // put into it on arrival, round the Overworld instead of the Nether
            if (u.bubble == null && u.entity instanceof ItemEntity) {
                event(String.format("removed a stray %s at %.0f %.0f %.0f (in no bubble)", describe(u), c.x(), c.y(), c.z()));
                u.entity.discard();
                it.remove();
                continue;
            }
            if (u.bubble == null) u.bubble = adopt(level, data, u, c, t);
            join(u.bubble, u);
            for (BubbleData.Bubble other : data.bubbles.values()) if (other != u.bubble) leave(other, u); // moved by a command etc.
        }
        return out;
    }

    public static BubbleData.Bubble bubbleAt(BubbleData data, D3 p) {
        BubbleData.Bubble best = null;
        double bestD = Double.MAX_VALUE;
        for (BubbleData.Bubble b : data.bubbles.values()) {
            double dx = Math.abs(p.x() - b.frame.slot.x()), dz = Math.abs(p.z() - b.frame.slot.z());
            if (dx < REGION && dz < REGION && dx + dz < bestD) { best = b; bestD = dx + dz; }
        }
        return best;
    }

    /** A unit near no bubble: give it one, with its last known canonical state (or a parking orbit). */
    static BubbleData.Bubble adopt(ServerLevel level, BubbleData data, Unit u, D3 centre, double t) {
        SolarSystem sys = Celestial.system();
        SolarSystem.State state = null;
        String how = "parking orbit";
        if (u.ship()) {
            for (ServerSubLevel b : u.bodies) {
                BubbleData.ShipState s = data.shipStates.get(b.getUniqueId());
                if (s == null) continue;
                SolarSystem.Body ref = sys.byName(s.ref());
                if (ref == null) continue;
                state = sys.coast(new SolarSystem.State(s.t(), s.r(), s.v(), ref), Math.max(0, t - s.t()), 5, 1e-3, null);
                how = "its last saved state (" + Math.round(t - s.t()) + " s old)";
                break;
            }
        }
        if (state == null) {
            SolarSystem.Body e = sys.overworld;
            double r = e.radius + PARKING_ALTITUDE;
            state = SolarSystem.State.fromRelative(t, e, new D3(r, 0, 0), new D3(0, 0, Math.sqrt(e.mu / r)));
        }
        // anchor so the unit's canonical state is `state` with the unit at its slot's centre
        // height-wise as it is now; then the unit is moved to a free slot near the origin (float
        // precision, see REGION): a ship arriving at its Overworld coordinates lands at the origin
        D3 here = new D3(centre.x(), 0, centre.z());
        D3 rel = SpaceBubble.mirror(centre.sub(here));
        SolarSystem.State anchor = new SolarSystem.State(t, state.r().sub(rel), state.v().sub(SpaceBubble.mirror(u.vMC)), state.ref());
        D3 slot = freeSlot(data);
        BubbleData.Bubble b = data.create(slot, anchor);
        D3 dp = slot.sub(here);
        if (dp.length() > 0.5) {
            move(level, u, dp, new D3(0, 0, 0));
            // its bounds move with it (Dec 10: they were left where it was, so the re-centring in the
            // same tick saw it hundreds of km off the new slot, flung it out by as much again, out of
            // the Overworld's sphere of influence, and the next tick adopted it into yet another
            // bubble, further out each time: 111 bubbles in a minute after logging in in space)
            u.lo = u.lo.add(dp);
            u.hi = u.hi.add(dp);
        }
        event(String.format("adopted %s at %.0f %.0f %.0f into new bubble %d around %s using %s", describe(u), centre.x(), centre.y(), centre.z(), b.id, state.ref().name, how));
        return b;
    }

    static void join(BubbleData.Bubble b, Unit u) {
        if (u.ship()) { for (ServerSubLevel s : u.bodies) if (b.ships.add(s.getUniqueId())) markDirty(); }
        else if (!(u.entity instanceof ItemEntity) && b.entities.add(u.entity.getUUID())) markDirty();
    }

    static void leave(BubbleData.Bubble b, Unit u) {
        if (u.ship()) for (ServerSubLevel s : u.bodies) b.ships.remove(s.getUniqueId());
        else b.entities.remove(u.entity.getUUID());
    }

    private static ServerLevel lastLevel;
    private static void markDirty() { if (lastLevel != null) BubbleData.get(lastLevel).setDirty(); }

    /** Forget ship bodies that left the space dimension (transfers out). */
    public static void forget(ServerLevel space, List<UUID> bodies) {
        BubbleData data = BubbleData.get(space);
        for (BubbleData.Bubble b : data.bubbles.values()) bodies.forEach(b.ships::remove);
        bodies.forEach(data.shipStates::remove);
        data.setDirty();
    }

    // ------------------------------------------------------------------ moving

    /** Move a unit by dp (and its velocity by dv) in Minecraft coordinates: no change in reality. */
    static void move(ServerLevel level, Unit u, D3 dp, D3 dv) {
        lastLevel = level;
        com.spacemod.flight.OrbitalGravity.frameShifted(level);
        List<FrameShift.Ship> ships = new ArrayList<>();
        List<Integer> ents = new ArrayList<>();
        if (u.ship()) for (ServerSubLevel b : u.bodies) {
            Vector3d p = b.logicalPose().position();
            ships.add(new FrameShift.Ship(b.getUniqueId(), p.x + dp.x(), p.y + dp.y(), p.z + dp.z()));
        }
        else ents.add(u.entity.getId());
        // players' own velocity changes by dv on their client (see FrameShift)
        List<Integer> pushed = new ArrayList<>();
        if (dv.lengthSq() > 0) {
            if (u.ship()) for (ServerPlayer sp : u.standing) pushed.add(sp.getId());
            else if (u.entity instanceof ServerPlayer sp) pushed.add(sp.getId());
        }
        PacketDistributor.sendToPlayersInDimension(level, new FrameShift(level.dimension().location(), dp.x(), dp.y(), dp.z(), ships, ents,
                dv.x(), dv.y(), dv.z(), pushed));

        if (u.ship()) {
            SubLevelPhysicsSystem phys = SubLevelPhysicsSystem.get(level);
            // players standing on the ship: Sable does not carry them through a teleport (Nov 27: left
            // 101 km behind), so move them with it now; the check two ticks later confirms
            Map<ServerPlayer, Vec3> expect = new HashMap<>();
            for (ServerPlayer sp : u.standing) {
                Vec3 to = sp.position().add(dp.x(), dp.y(), dp.z());
                expect.put(sp, to);
                sp.connection.teleport(to.x, to.y, to.z, sp.getYRot(), sp.getXRot(), EnumSet.allOf(RelativeMovement.class));
                LAST_POS.put(sp.getUUID(), to); // velocity: added by their client (FrameShift.pushed)
            }
            for (ServerSubLevel b : u.bodies) {
                if (b.isRemoved()) continue;
                Pose3d pose = b.logicalPose();
                Vector3d target = new Vector3d(pose.position()).add(dp.x(), dp.y(), dp.z());
                level.getChunk((int) Math.floor(target.x) >> 4, (int) Math.floor(target.z) >> 4); // load (void: instant)
                ChunkPos cp = new ChunkPos((int) Math.floor(target.x) >> 4, (int) Math.floor(target.z) >> 4);
                level.getChunkSource().addRegionTicket(TICKET, cp, 2, cp, true);
                if (phys != null) {
                    phys.getPipeline().teleport(b, target, pose.orientation());
                    if (dv.lengthSq() > 0) kick(b, new Vector3d(dv.x(), dv.y(), dv.z()));
                }
                pose.position().set(target);
                ((Pose3d) b.lastPose()).position().add(dp.x(), dp.y(), dp.z());
                b.latestLinearVelocity.add(dv.x(), dv.y(), dv.z());
                b.updateBoundingBox();
                b.forceUpdateGlobalBounds();
            }
            // players standing on the ship follow it through Sable; check, and correct if not
            if (!expect.isEmpty()) NEXT_TICK.add(() -> NEXT_TICK.add(() -> {
                for (Map.Entry<ServerPlayer, Vec3> e : expect.entrySet()) {
                    ServerPlayer sp = e.getKey();
                    double off = sp.position().distanceTo(e.getValue());
                    if (off > 8) {
                        Vec3 to = e.getValue(); // vanilla's teleport takes the absolute target; the flags only shape the packet
                        sp.connection.teleport(to.x, to.y, to.z, sp.getYRot(), sp.getXRot(), EnumSet.allOf(RelativeMovement.class));
                        LAST_POS.put(sp.getUUID(), to);
                        event(String.format("standing player %s did not follow the ship (%.0f m off): moved", sp.getScoreboardName(), off));
                    } else event(String.format("standing player %s followed the ship (%.2f m off)", sp.getScoreboardName(), off));
                }
            }));
        } else {
            Entity e = u.entity;
            if (e instanceof ServerPlayer sp) {
                // absolute target (Nov 27 bug: passing dp here sent the player to dp itself, and two bubbles
                // then re-centred back and forth 3,500 times); relative flags keep the client's own
                // position and rotation smooth
                sp.connection.teleport(sp.getX() + dp.x(), sp.getY() + dp.y(), sp.getZ() + dp.z(), sp.getYRot(), sp.getXRot(), EnumSet.allOf(RelativeMovement.class));
                LAST_POS.put(sp.getUUID(), sp.position()); // velocity: added by their client (FrameShift.pushed)
            } else {
                e.teleportTo(e.getX() + dp.x(), e.getY() + dp.y(), e.getZ() + dp.z());
                e.setDeltaMovement(e.getDeltaMovement().add(dv.x() / 20, dv.y() / 20, dv.z() / 20));
                e.hurtMarked = true;
            }
        }
    }

    /**
     * Jupiter and Saturn for players and things on their own (Dec 6: on EVA you fell right through
     * Jupiter; only ships were pushed, in Flight.spaceDrag): deep in the clouds the pressure turns
     * an inward fall round and pushes them back out, as for ships (GasGiant.pushedRadialSpeed).
     */
    static void giantPushBack(Unit u, SpaceBubble f, double tu, long now) {
        Entity e = u.entity;
        if (e.getVehicle() != null) return; // seated: their ship is pushed
        SolarSystem.State s = f.fromMC(new D3(e.getX(), e.getY(), e.getZ()), u.vMC, tu);
        SolarSystem.Body ref = s.ref();
        if (!com.spacemod.planet.GasGiant.is(ref)) return;
        D3 r = s.relR(), v = s.relV();
        double rl = r.length();
        if (rl < 1e-6) return;
        double h = rl - ref.radius;
        D3 up = r.scale(1.0 / rl);
        double vr = v.dot(up), vr2 = com.spacemod.planet.GasGiant.pushedRadialSpeed(h, vr);
        if (vr2 == vr) return;
        // a player's speed is measured from their last move, a tick or two behind the motion sent to
        // them: push them again only once that has shown up (a few ticks), not on top of it
        if (e instanceof ServerPlayer && now - BELOW_WARNED.getOrDefault("pushT:" + u.id, -10000L) < 4) return;
        BELOW_WARNED.put("pushT:" + u.id, now);
        D3 dvMC = SpaceBubble.mirror(up.scale(vr2 - vr)); // canonical -> Minecraft (m/s)
        e.setDeltaMovement(e.getDeltaMovement().add(dvMC.x() / 20, dvMC.y() / 20, dvMC.z() / 20));
        e.hurtMarked = true; // players: the server sends them the new motion
        u.vMC = u.vMC.add(dvMC);
        if (e instanceof ServerPlayer sp && now - BELOW_WARNED.getOrDefault("push:" + u.id, -10000L) > 60) {
            BELOW_WARNED.put("push:" + u.id, now);
            sp.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    String.format("%s's crushing pressure pushes you back out (%.0f m above the cloud tops)", ref.name, h)), true);
            event(String.format("%s pushed back out of %s at %.0f m above the cloud tops (radial %.2f -> %.2f m/s)", describe(u), ref.name, h, vr, vr2));
        }
    }

    // ------------------------------------------------------------------ geometry

    /**
     * A body's world box from its blocks and its current pose. Not Sable's boundingBox(): right
     * after a teleport that spans the old and new place (a 100 km box whose centre was halfway, so
     * the ship looked like it was in no bubble and was adopted into a new one, Nov 27).
     */
    static double[] worldBox(ServerSubLevel b) {
        dev.ryanhcode.sable.companion.math.BoundingBox3ic pb = b.getPlot().getBoundingBox();
        if (pb.minX() > pb.maxX()) {
            BoundingBox3dc bb = b.boundingBox();
            return new double[]{bb.minX(), bb.minY(), bb.minZ(), bb.maxX(), bb.maxY(), bb.maxZ()};
        }
        double[] box = null;
        Pose3d pose = b.logicalPose();
        Vector3d w = new Vector3d();
        for (int i = 0; i < 8; i++) {
            double x = (i & 1) == 0 ? pb.minX() : pb.maxX() + 1, y = (i & 2) == 0 ? pb.minY() : pb.maxY() + 1, z = (i & 4) == 0 ? pb.minZ() : pb.maxZ() + 1;
            pose.transformPosition(new Vector3d(x, y, z), w);
            box = grow(box, w.x, w.y, w.z, w.x, w.y, w.z);
        }
        return box;
    }

    static double[] grow(double[] b, double x0, double y0, double z0, double x1, double y1, double z1) {
        if (b == null) return new double[]{x0, y0, z0, x1, y1, z1};
        return new double[]{Math.min(b[0], x0), Math.min(b[1], y0), Math.min(b[2], z0), Math.max(b[3], x1), Math.max(b[4], y1), Math.max(b[5], z1)};
    }

    /** Canonical box (heliocentric) of a Minecraft box in a bubble. */
    static D3[] canonicalBox(SpaceBubble f, D3 lo, D3 hi, double t) {
        D3 a = f.anchorAt(t).r();
        D3 l = SpaceBubble.mirror(lo.sub(f.slot)), h = SpaceBubble.mirror(hi.sub(f.slot));
        D3 min = new D3(Math.min(l.x(), h.x()), Math.min(l.y(), h.y()), Math.min(l.z(), h.z()));
        D3 max = new D3(Math.max(l.x(), h.x()), Math.max(l.y(), h.y()), Math.max(l.z(), h.z()));
        return new D3[]{a.add(min), a.add(max)};
    }

    /** Bounds of units relative to the bubble's anchor (relative = true) or heliocentric. */
    static D3[] canonicalBounds(BubbleData.Bubble b, List<Unit> units, double t, boolean relative) {
        double[] box = null;
        D3 a = b.frame.anchorAt(t).r();
        for (Unit u : units) {
            D3[] c = canonicalBox(b.frame, u.lo, u.hi, t);
            D3 lo = relative ? c[0].sub(a) : c[0], hi = relative ? c[1].sub(a) : c[1];
            box = grow(box, lo.x(), lo.y(), lo.z(), hi.x(), hi.y(), hi.z());
        }
        return new D3[]{new D3(box[0], box[1], box[2]), new D3(box[3], box[4], box[5])};
    }

    /**
     * The free slot nearest the origin (not the origin itself, where ships arriving at their Overworld
     * coordinates land): no bubble's slot and no recorded ship within reach of it.
     */
    public static D3 freeSlot(BubbleData data) {
        for (int ring = 1; ring < 64; ring++) {
            for (int i = -ring; i <= ring; i++) for (int j = -ring; j <= ring; j++) {
                if (Math.max(Math.abs(i), Math.abs(j)) != ring) continue;
                D3 s = new D3(i * SLOT_GRID, 0, j * SLOT_GRID);
                boolean free = true;
                for (BubbleData.Bubble b : data.bubbles.values()) {
                    if (Math.abs(b.frame.slot.x() - s.x()) < SLOT_GRID / 2 && Math.abs(b.frame.slot.z() - s.z()) < SLOT_GRID / 2) { free = false; break; }
                }
                // nor a slot kept for a ship on its way up (Dec 6: taken in the 3 s before it came)
                if (free) for (D3 r : HandOff.reservedSlots()) {
                    if (Math.abs(r.x() - s.x()) < SLOT_GRID / 2 && Math.abs(r.z() - s.z()) < SLOT_GRID / 2) { free = false; break; }
                }
                if (free) for (BubbleData.ShipState st : data.shipStates.values()) {
                    if (st.p() != null && Math.abs(st.p().x() - s.x()) < REGION && Math.abs(st.p().z() - s.z()) < REGION) { free = false; break; }
                }
                if (free) return s;
            }
        }
        throw new IllegalStateException("no free bubble slot");
    }

    static String describe(Unit u) {
        if (u.ship()) return "ship " + u.bodies.get(0).getUniqueId().toString().substring(0, 8) + " (" + u.bodies.size() + " bodies" + (u.standing.isEmpty() ? "" : ", " + u.standing.size() + " standing") + ")";
        return (u.entity instanceof ServerPlayer p ? "player " + p.getScoreboardName() : u.entity.getType().toShortString());
    }
}
