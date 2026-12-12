package com.spacemod.test;

import com.spacemod.SpaceMod;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.Atlas.Side;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.PlanetWrapHandler;
import com.spacemod.planet.Planets;
import com.spacemod.planet.RigidMap;
import com.spacemod.seam.Alias;
import com.spacemod.seam.AliasGetter;
import com.spacemod.seam.ChunkRotation;
import com.spacemod.seam.PacketFolding;
import com.spacemod.seam.PlayerView;
import com.spacemod.seam.Seam;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.Holder;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * In-game tests for the cube-sphere corners and edges, on a real server (run with
 * {@code gradlew runGameTestServer}; results are in run/logs/latest.log).
 *
 * Every test runs over all 8 cube corners, approached from each of the 3 faces that meet there.
 */
@GameTestHolder(SpaceMod.MODID)
@PrefixGameTestTemplate(false)
public final class CornerGameTests {

    private static final int Y = 120; // well above any flat test terrain

    /** Collects failures so one test reports everything it found. */
    private static final class Report {
        final String name;
        final List<String> fails = new ArrayList<>();
        int checks;

        Report(String name) {
            this.name = name;
        }

        void check(boolean ok, String what) {
            checks++;
            if (!ok && fails.size() < 25) fails.add(what);
            else if (!ok) fails.add("...");
        }

        void finish(GameTestHelper helper) {
            SpaceMod.LOGGER.info("[corner tests] {}: {} checks, {} failures", name, checks, fails.size());
            for (String f : fails) SpaceMod.LOGGER.info("[corner tests]   FAIL {}", f);
            if (fails.isEmpty()) helper.succeed();
            else helper.fail(name + ": " + fails.size() + " of " + checks + " checks failed, first: " + fails.get(0));
        }
    }

    private static Atlas atlas() {
        return Atlas.of(Planets.get(net.minecraft.world.level.Level.OVERWORLD).circumference());
    }

    /** A face corner in home coordinates plus the two sides that meet there. */
    private record FaceCorner(Face face, int hx, int hz, Side sideX, Side sideZ) {}

    private static List<FaceCorner> faceCorners(Atlas a) {
        List<FaceCorner> out = new ArrayList<>();
        for (Face f : Face.values()) {
            for (int sx = 0; sx < 2; sx++) {
                for (int sz = 0; sz < 2; sz++) {
                    int hx = sx == 0 ? a.x0(f) : a.x0(f) + a.size();
                    int hz = sz == 0 ? a.z0(f) : a.z0(f) + a.size();
                    out.add(new FaceCorner(f, hx, hz, sx == 0 ? Side.WEST : Side.EAST, sz == 0 ? Side.NORTH : Side.SOUTH));
                }
            }
        }
        return out; // 24 = 8 corners x 3 faces
    }

    /** Block just inside the face, {@code in} blocks from both corner edges, {@code along} further along one. */
    private static BlockPos inside(Atlas a, FaceCorner fc, int inX, int inZ) {
        int x = fc.hx() - fc.sideX().dx * inX - (fc.sideX().dx > 0 ? 1 : 0);
        int z = fc.hz() - fc.sideZ().dz * inZ - (fc.sideZ().dz > 0 ? 1 : 0);
        return new BlockPos(a.toCanonicalBlockX(x), Y, z);
    }

    private static boolean turned(Atlas a, Face f, Side s) {
        return a.edge(f, s).map().r != 0;
    }

    private static void load(ServerLevel level, BlockPos p) {
        level.getChunk(p.getX() >> 4, p.getZ() >> 4);
    }

    private static Direction dir(Side s) {
        return switch (s) { case EAST -> Direction.EAST; case WEST -> Direction.WEST; case NORTH -> Direction.NORTH; case SOUTH -> Direction.SOUTH; };
    }

    // ==================================================================================
    // 1. Every block across a turned edge or corner is one real block, from every side.
    // ==================================================================================
    @GameTest(template = "empty", timeoutTicks = 400)
    public static void cornerBlocksHaveOneIdentity(GameTestHelper helper) {
        Report r = new Report("cornerBlocksHaveOneIdentity");
        ServerLevel level = helper.getLevel();
        Atlas a = atlas();
        BlockState stairsNorth = Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH);
        for (FaceCorner fc : faceCorners(a)) {
            for (int along : new int[]{0, 2, 7, 40}) {
                for (Side s : new Side[]{fc.sideX(), fc.sideZ()}) {
                    if (!turned(a, fc.face(), s)) continue;
                    // block on the face at the edge, 'along' blocks from the corner
                    BlockPos b = s.isX() ? inside(a, fc, 0, along) : inside(a, fc, along, 0);
                    BlockPos q = b.relative(dir(s)); // one step over the edge: an unused-area position
                    String tag = fc.face() + " corner(" + fc.hx() + "," + fc.hz() + ") " + s + " along " + along;
                    Alias.Hit h = Alias.resolve(a, q.getX(), q.getZ());
                    r.check(h != null, tag + ": no real block across the edge");
                    if (h == null) continue;
                    BlockPos real = h.pos(Y);
                    r.check(a.sphere().faceAt(real.getX() + 0.5, real.getZ() + 0.5) != null, tag + ": answer is not on a face " + real);
                    // symmetric: from the real block, one step back over the same edge is b again
                    Direction back = ChunkRotation.rotate(dir(s).getOpposite(), h.turns());
                    BlockPos backQ = real.relative(back);
                    Alias.Hit hb = Alias.resolve(a, backQ.getX(), backQ.getZ());
                    BlockPos backReal = hb == null ? backQ : hb.pos(Y);
                    if (real.equals(b)) {
                        // The shared corner spot, and the fixed rule picked the neighbour it has
                        // from the third face, which is b itself. Valid; nothing to step back from.
                        r.check(Alias.resolve(a, q.getX(), q.getZ()).equals(h), tag + ": corner spot not deterministic");
                    } else if (backQ.equals(q)) { // the shared corner spot, seen from the other face
                        // The empty spot diagonally outside a face corner borders two different
                        // real corner blocks (one per face). Players resolve it through their chart;
                        // the static alias needs one fixed answer, so it must be one of the two.
                        r.check(backReal.equals(real) || backReal.equals(b), tag + ": corner spot resolves to " + backReal);
                    } else {
                        r.check(backReal.equals(b), tag + ": stepping back from " + real + " lands on " + backReal + ", expected " + b);
                    }
                    // write through the edge, read on the real face (turned), read back through the edge
                    load(level, q);
                    load(level, real);
                    level.setBlock(q, stairsNorth, 3);
                    BlockState atReal = level.getBlockState(real);
                    r.check(atReal.is(Blocks.OAK_STAIRS) && atReal.getValue(StairBlock.FACING) == ChunkRotation.rotate(Direction.NORTH, h.turns()),
                            tag + ": placed through edge, real block is " + atReal);
                    BlockState viaEdge = level.getBlockState(q);
                    r.check(viaEdge.is(Blocks.OAK_STAIRS) && viaEdge.getValue(StairBlock.FACING) == Direction.NORTH,
                            tag + ": read back through edge gives " + viaEdge);
                    // break from the other side
                    level.setBlock(real, Blocks.AIR.defaultBlockState(), 3);
                    r.check(level.getBlockState(q).isAir(), tag + ": broken on real face, still visible through edge");
                }
            }
            // diagonal: past both edges at the corner (the quadrant behind the corner)
            for (int d : new int[]{1, 3}) {
                BlockPos b = inside(a, fc, 0, 0);
                BlockPos q = b.relative(dir(fc.sideX()), d).relative(dir(fc.sideZ()), d);
                Alias.Hit h = Alias.resolve(a, q.getX(), q.getZ());
                if (a.sphere().faceAt(q.getX() + 0.5, q.getZ() + 0.5) != null) continue; // contiguous faces: real already
                r.check(h != null && a.sphere().faceAt(h.x() + 0.5, h.z() + 0.5) != null,
                        fc.face() + " corner(" + fc.hx() + "," + fc.hz() + ") diagonal " + d + ": " + h);
            }
        }
        r.finish(helper);
    }

    // ==================================================================================
    // 2. Entities collide with the real blocks across turned edges.
    // ==================================================================================
    @GameTest(template = "empty", timeoutTicks = 400)
    public static void collisionAcrossEdges(GameTestHelper helper) {
        Report r = new Report("collisionAcrossEdges");
        ServerLevel level = helper.getLevel();
        Atlas a = atlas();
        for (FaceCorner fc : faceCorners(a)) {
            for (Side s : new Side[]{fc.sideX(), fc.sideZ()}) {
                if (!turned(a, fc.face(), s)) continue;
                BlockPos b = s.isX() ? inside(a, fc, 0, 5) : inside(a, fc, 5, 0);
                BlockPos q = b.relative(dir(s));
                Alias.Hit h = Alias.resolve(a, q.getX(), q.getZ());
                if (h == null) { r.check(false, "no alias for " + q); continue; }
                load(level, q);
                load(level, h.pos(Y));
                AABB box = new AABB(q.getX() + 0.2, Y + 0.1, q.getZ() + 0.2, q.getX() + 0.8, Y + 0.9, q.getZ() + 0.8);
                level.setBlock(h.pos(Y), Blocks.STONE.defaultBlockState(), 3);
                r.check(!level.noCollision(box), fc.face() + " " + s + ": no collision with real stone across the edge");
                AliasGetter g = new AliasGetter(level, a, null);
                r.check(g.getBlockState(q).is(Blocks.STONE), fc.face() + " " + s + ": collision view shows " + g.getBlockState(q));
                level.setBlock(h.pos(Y), Blocks.AIR.defaultBlockState(), 3);
                r.check(level.noCollision(box), fc.face() + " " + s + ": still colliding after the real block was removed");
            }
        }
        r.finish(helper);
    }

    // ==================================================================================
    // 3. A player walking through every corner: continuous real motion, direction and camera
    //    consistent, server position always on a real face, small steps for vanilla's checks.
    // ==================================================================================
    @GameTest(template = "empty", timeoutTicks = 1200)
    public static void playersWalkThroughCorners(GameTestHelper helper) {
        Report r = new Report("playersWalkThroughCorners");
        ServerLevel level = helper.getLevel();
        Atlas a = atlas();
        CubeSphere s = a.sphere();
        int scenario = 0;
        for (FaceCorner fc : faceCorners(a)) {
            for (String path : new String[]{"diagonal", "alongEdge", "zigzag", "circle"}) {
                scenario++;
                FakePlayer p = FakePlayerFactory.get(level, new com.mojang.authlib.GameProfile(
                        java.util.UUID.nameUUIDFromBytes(("walker" + scenario).getBytes()), "walker" + scenario));
                BlockPos start = inside(a, fc, 40, 25);
                p.moveTo(start.getX() + 0.5, Y, start.getZ() + 0.5, 0, 0);
                Seam.forget(p);
                PlayerView v = Seam.view(p);
                String tag = fc.face() + " corner(" + fc.hx() + "," + fc.hz() + ") " + path;
                // corner and direction toward it in client coordinates (client = real at the start)
                double kx = v.chart.toClient().x(fc.hx(), fc.hz()), kz = v.chart.toClient().z(fc.hx(), fc.hz());
                double cx = v.clientX, cz = v.clientZ;
                List<double[]> pts = path(path, cx, cz, kx, kz);
                V3 prev = s.point(p.getX(), p.getZ());
                double[] prevC = pts.get(0);
                r.check(v.sampleTravel(Y) == 0, tag + ": initial position counted as flight");
                for (double[] c : pts) {
                    // walk with the camera facing the direction of travel
                    double mdx = c[0] - prevC[0], mdz = c[1] - prevC[1];
                    float yaw = mdx == 0 && mdz == 0 ? 0 : (float) Math.toDegrees(Math.atan2(-mdx, mdz));
                    ServerboundMovePlayerPacket pkt = new ServerboundMovePlayerPacket.PosRot(c[0], Y, c[1], yaw, 0, true);
                    PacketFolding.foldMovePlayer(p, pkt);
                    double bx = p.getX(), bz = p.getZ(); // after any silent transfer: same face as nx, nz
                    double nx = pkt.getX(0), nz = pkt.getZ(0);
                    // vanilla needs a small step from the (possibly silently moved) server position
                    double step = Math.hypot(nx - p.getX(), nz - p.getZ());
                    double moved = Math.hypot(mdx, mdz);
                    double travel = v.sampleTravel(Y);
                    r.check(Math.abs(travel - moved) < 1e-6, tag + ": chart travel " + travel + " vs " + moved);
                    r.check(step <= moved + 1e-6, tag + ": step after transfer " + step + " > client step " + moved);
                    p.moveTo(nx, Y, nz, pkt.getYRot(0), 0); // what vanilla does with the packet
                    r.check(s.faceAt(nx, nz) != null, tag + ": server position off every face " + nx + "," + nz);
                    V3 now = s.point(nx, nz);
                    double real = Math.acos(Math.min(1, prev.dot(now))) * s.radius();
                    r.check(real <= moved * 1.15 + 0.02, tag + ": real jump " + real + " for client step " + moved + " at " + nx + "," + nz);
                    // camera: server yaw must point along the real direction of travel
                    if (moved > 0.2 && real > 0.1) {
                        double ddx = nx - bx, ddz = nz - bz;
                        if (Math.hypot(ddx, ddz) < 2) { // not across a silent transfer
                            double yx = -Math.sin(Math.toRadians(p.getYRot())), yz = Math.cos(Math.toRadians(p.getYRot()));
                            double dot = (yx * ddx + yz * ddz) / Math.hypot(ddx, ddz);
                            r.check(dot > 0.95, tag + ": facing differs from movement (dot " + dot + ") at " + nx + "," + nz);
                        }
                    }
                    prev = now;
                    prevC = c;
                }
                Seam.forget(p);
            }
        }
        r.finish(helper);
    }

    private static List<double[]> path(String kind, double cx, double cz, double kx, double kz) {
        List<double[]> pts = new ArrayList<>();
        double dx = kx - cx, dz = kz - cz, len = Math.hypot(dx, dz), ux = dx / len, uz = dz / len;
        switch (kind) {
            case "diagonal" -> { for (double t = 0; t <= len + 60; t += 0.3) pts.add(new double[]{cx + ux * t, cz + uz * t}); }
            case "alongEdge" -> {
                double sx = Math.signum(kx - cx), sz = Math.signum(kz - cz);
                for (double t = 0; t <= 1; t += 0.01) pts.add(new double[]{cx + (kx - cx) * t, cz + (kz - 30 * sz - cz) * t});
                for (double t = 0; t <= 80; t += 0.3) pts.add(new double[]{kx, kz - 30 * sz + sz * t});
            }
            case "zigzag" -> {
                double sx = Math.signum(kx - cx), sz = Math.signum(kz - cz);
                for (double t = 0; t <= 1; t += 0.01) pts.add(new double[]{cx + (kx - 3 * sx - cx) * t, cz + (kz - 12 * sz - cz) * t});
                for (int k = 0; k < 10; k++) {
                    double from = kx - 3 * sx, to = kx + 3 * sx;
                    if (k % 2 == 1) { double tmp = from; from = to; to = tmp; }
                    for (double t = 0; t <= 1; t += 0.05) pts.add(new double[]{from + (to - from) * t, kz - 12 * sz});
                }
            }
            default -> { // circle of radius 10 around the corner
                for (double t = 0; t <= 1; t += 0.01) pts.add(new double[]{cx + ux * (len - 10) * t, cz + uz * (len - 10) * t});
                double a0 = Math.atan2(-uz, -ux);
                for (double t = 0; t <= 2 * Math.PI * 10; t += 0.3) pts.add(new double[]{kx + 10 * Math.cos(a0 + t / 10), kz + 10 * Math.sin(a0 + t / 10)});
            }
        }
        return pts;
    }

    // ==================================================================================
    // 4. What a player sees near a corner maps back to the same real block (mine/place from
    //    any copy), and turned block states are turned back correctly.
    // ==================================================================================
    @GameTest(template = "empty", timeoutTicks = 600)
    public static void viewsMapBackToRealBlocks(GameTestHelper helper) {
        Report r = new Report("viewsMapBackToRealBlocks");
        ServerLevel level = helper.getLevel();
        Atlas a = atlas();
        int n = 0;
        for (FaceCorner fc : faceCorners(a)) {
            n++;
            FakePlayer p = FakePlayerFactory.get(level, new com.mojang.authlib.GameProfile(
                    java.util.UUID.nameUUIDFromBytes(("viewer" + n).getBytes()), "viewer" + n));
            BlockPos start = inside(a, fc, 6, 4);
            p.moveTo(start.getX() + 0.5, Y, start.getZ() + 0.5, 0, 0);
            Seam.forget(p);
            PlayerView v = Seam.view(p);
            v.current = v.build(4);
            java.util.Map<Long, Integer> copies = new java.util.HashMap<>();
            for (var cell : v.current.cells().values()) {
                copies.merge(net.minecraft.world.level.ChunkPos.asLong(cell.canonicalX(), cell.canonicalZ()), 1, Integer::sum);
            }
            for (var cell : v.current.cells().values()) {
                // a block in the middle of every visible real chunk
                int rx = cell.canonicalX() * 16 + 5, rz = cell.canonicalZ() * 16 + 9;
                BlockPos real = new BlockPos(rx, Y, rz);
                BlockState sent = Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH);
                Packet<?> out = PacketFolding.toClient(p, new ClientboundBlockUpdatePacket(real, sent));
                List<ClientboundBlockUpdatePacket> ups = new ArrayList<>();
                unbundle(out, pk -> { if (pk instanceof ClientboundBlockUpdatePacket u) ups.add(u); });
                r.check(!ups.isEmpty(), fc.face() + ": real block " + real + " in view but no update sent");
                for (ClientboundBlockUpdatePacket u : ups) {
                    // the client mines what it sees there: must hit the same real block
                    ServerboundPlayerActionPacket mine = new ServerboundPlayerActionPacket(
                            ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, u.getPos(), Direction.UP);
                    PacketFolding.foldPlayerAction(p, mine);
                    r.check(mine.getPos().equals(real), fc.face() + ": client " + u.getPos() + " mines " + mine.getPos() + ", expected " + real);
                    // turning the drawn state back gives the real one
                    int turns = v.chart.placePoint(u.getPos().getX() + 0.5, u.getPos().getZ() + 0.5).clientToHome().r;
                    BlockState back = u.getBlockState().rotate(ChunkRotation.rotation(turns));
                    r.check(back.getValue(StairBlock.FACING) == Direction.NORTH,
                            fc.face() + ": drawn " + u.getBlockState() + " turns back to " + back);
                }
            }
            // only the 90-degree wedge behind the corner may repeat land: at most one quadrant of
            // the (view distance + 1) disc, and never more than two copies of a chunk
            long dup = copies.values().stream().filter(c -> c > 1).count();
            int most = copies.values().stream().mapToInt(Integer::intValue).max().orElse(0);
            r.check(dup <= 5 * 5, fc.face() + ": " + dup + " real chunks shown twice, more than one quadrant");
            r.check(most <= 2, fc.face() + ": a real chunk is shown " + most + " times");
            // Use the flight test's render distance. A new copy of terrain at a
            // corner must not resend or invalidate the copy already on screen.
            v.current = v.build(12);
            for (var group : v.current.byCanonical().values()) {
                if (group.size() < 2) continue;
                var cell = group.get(1);
                LevelChunk real = level.getChunk(cell.canonicalX(), cell.canonicalZ());
                var packet = new ClientboundLevelChunkWithLightPacket(real, level.getLightEngine(), null, null);
                v.extraCopies.add(cell.clientChunk());
                v.sendingCopies.add(cell.canonicalChunk());
                int priority = v.priority(cell.canonicalChunk(), true, 100);
                r.check(priority == com.spacemod.seam.ChunkBudget.deliveryOrder(
                        cell.clientChunkX() - net.minecraft.world.level.ChunkPos.getX(v.clientChunk()),
                        cell.clientChunkZ() - net.minecraft.world.level.ChunkPos.getZ(v.clientChunk()), 12, 3),
                        "wrong client copy prioritized");
                Packet<?> copy = PacketFolding.toClient(p, packet);
                r.check(copy instanceof ClientboundLevelChunkWithLightPacket c
                        && c.getX() == cell.clientChunkX() && c.getZ() == cell.clientChunkZ(),
                        "copy-only send did not target exactly the new cell");
                r.check(v.extraCopies.isEmpty() && v.sendingCopies.isEmpty(), "copy left queued");
                List<Packet<?>> full = new ArrayList<>();
                unbundle(PacketFolding.toClient(p, packet), full::add);
                r.check(full.size() == group.size(), "ordinary full update lost a copy");

                // Change the requested copy twice before the next batch. Incremental
                // packets must reach the other copy but never touch the old terrain.
                long slot = cell.clientChunk();
                v.swaps.defer(slot, 100);
                v.swaps.defer(slot, 101);
                v.extraCopies.add(slot);
                if (!com.spacemod.seam.ChunkSwaps.nearby(slot, v.clientChunk())) {
                    r.check(v.priority(cell.canonicalChunk(), true, 101) < priority,
                            "waiting replacement did not outrank an ordinary copy");
                }
                v.sendingCopies.add(cell.canonicalChunk());
                List<Packet<?>> updates = new ArrayList<>();
                unbundle(PacketFolding.toClient(p, new ClientboundBlockUpdatePacket(
                        real.getPos().getMiddleBlockPosition(Y), Blocks.STONE.defaultBlockState())), updates::add);
                r.check(updates.size() == group.size() - 1, "update reached a stale slot or skipped a live copy");
                List<Packet<?>> pair = new ArrayList<>();
                Packet<?> swapped = PacketFolding.toClient(p, packet);
                unbundle(swapped, pair::add);
                r.check(swapped instanceof ClientboundBundlePacket && pair.size() == 2
                        && pair.get(0) instanceof net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket forget
                        && forget.pos().toLong() == slot
                        && pair.get(1) instanceof ClientboundLevelChunkWithLightPacket next
                        && next.getX() == cell.clientChunkX() && next.getZ() == cell.clientChunkZ(),
                        "replacement was not paired with its own forget");
                r.check(v.swaps.size() == 0 && v.extraCopies.isEmpty(), "completed swap left queued");

                long far = net.minecraft.world.level.ChunkPos.asLong(-6, 1);
                List<Long> dropped = new ArrayList<>();
                v.swaps.defer(far, 100);
                v.swaps.defer(far, 103);
                r.check(v.swaps.deadline(far, 101) == 2 && v.swaps.deadline(far, 102) == 1
                        && v.swaps.deadline(far, 103) == 0, "replacement priority timing");
                v.swaps.flush(103, 0, dropped::add);
                r.check(dropped.isEmpty(), "premature drop");
                v.swaps.flush(104, 0, dropped::add);
                r.check(dropped.equals(List.of(far)), "a reversal extended a stale slot");
                r.check(v.swaps.deadline(far, 104) == 3, "expired slot kept its priority");
                v.swaps.defer(far, 105);
                v.swaps.flush(106, net.minecraft.world.level.ChunkPos.asLong(-3, 0), dropped::add);
                r.check(dropped.size() == 2 && !v.swaps.waiting(far)
                        && v.swaps.expired == 1 && v.swaps.approached == 1, "nearby terrain retained a stale copy");
                break;
            }
            Seam.forget(p);
        }
        r.finish(helper);
    }

    private static void unbundle(Packet<?> p, Consumer<Packet<?>> out) {
        if (p == null) return;
        if (p instanceof ClientboundBundlePacket b) {
            for (Packet<?> s : b.subPackets()) unbundle(s, out);
        } else {
            out.accept(p);
        }
    }

    // ==================================================================================
    // 5. Chunks seen through a turned edge are turned correctly (blocks, states, heights).
    // ==================================================================================
    @GameTest(template = "empty", timeoutTicks = 400)
    public static void turnedChunksMatchRealChunks(GameTestHelper helper) {
        Report r = new Report("turnedChunksMatchRealChunks");
        ServerLevel level = helper.getLevel();
        BlockPos base = new BlockPos(2048 + 16 * 3, Y, -2048 + 16 * 2); // a chunk on E1 near a turned edge
        LevelChunk chunk = level.getChunk(base.getX() >> 4, base.getZ() >> 4);
        int bx = chunk.getPos().getMinBlockX(), bz = chunk.getPos().getMinBlockZ();
        Direction[] dirs = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
        int[][] spots = {{1, 2}, {14, 3}, {7, 15}, {0, 0}, {15, 15}};
        for (int i = 0; i < spots.length; i++) {
            level.setBlock(new BlockPos(bx + spots[i][0], Y, bz + spots[i][1]),
                    Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, dirs[i % 4]), 3);
        }
        level.setBlock(new BlockPos(bx + 3, Y + 20, bz + 12), Blocks.GLASS.defaultBlockState(), 3); // a tall spot for heightmaps
        ClientboundLevelChunkWithLightPacket orig = new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null);
        var biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        for (int q = 1; q <= 3; q++) {
            ClientboundLevelChunkWithLightPacket turned = ChunkRotation.chunk(orig, chunk, q, 0, 0);
            long hits = ChunkRotation.cacheHits();
            var again = ChunkRotation.chunk(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null),
                    chunk, q, 3, -5);
            r.check(ChunkRotation.cacheHits() == hits + 1 && again.getX() == 3 && again.getZ() == -5
                    && again.getChunkData().getReadBuffer().equals(turned.getChunkData().getReadBuffer()),
                    "cached terrain differed from the first send");
            FriendlyByteBuf buf = turned.getChunkData().getReadBuffer();
            LevelChunkSection[] sections = new LevelChunkSection[chunk.getSections().length];
            for (int i = 0; i < sections.length; i++) {
                sections[i] = new LevelChunkSection(biomes);
                sections[i].read(buf);
            }
            int sec = chunk.getSectionIndex(Y);
            for (int i = 0; i < spots.length; i++) {
                int x = spots[i][0], z = spots[i][1];
                int tx = switch (q) { case 1 -> 15 - z; case 2 -> 15 - x; default -> z; };
                int tz = switch (q) { case 1 -> x; case 2 -> 15 - z; default -> 15 - x; };
                BlockState got = sections[sec].getBlockState(tx, Y & 15, tz);
                Direction want = ChunkRotation.rotate(dirs[i % 4], q);
                r.check(got.is(Blocks.OAK_STAIRS) && got.getValue(StairBlock.FACING) == want,
                        "turn " + q + ": block from (" + x + "," + z + ") at (" + tx + "," + tz + ") is " + got + ", expected stairs facing " + want);
            }
            // every block of every section moved correctly
            int wrong = 0;
            for (int s2 = 0; s2 < sections.length; s2++) {
                LevelChunkSection src = chunk.getSections()[s2];
                for (int y = 0; y < 16; y += 3) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    int tx = switch (q) { case 1 -> 15 - z; case 2 -> 15 - x; default -> z; };
                    int tz = switch (q) { case 1 -> x; case 2 -> 15 - z; default -> 15 - x; };
                    if (sections[s2].getBlockState(tx, y, tz) != src.getBlockState(x, y, z).rotate(ChunkRotation.rotation(q))) wrong++;
                }
            }
            r.check(wrong == 0, "turn " + q + ": " + wrong + " blocks in the wrong place or state");
        }
        BlockPos changed = new BlockPos(bx + 4, Y, bz + 6);
        BlockState previous = level.getBlockState(changed);
        level.setBlock(changed, previous.is(Blocks.GOLD_BLOCK) ? Blocks.STONE.defaultBlockState() : Blocks.GOLD_BLOCK.defaultBlockState(), 3);
        long misses = ChunkRotation.cacheMisses();
        var edited = ChunkRotation.chunk(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null),
                chunk, 1, 0, 0);
        FriendlyByteBuf data = edited.getChunkData().getReadBuffer();
        LevelChunkSection section = new LevelChunkSection(biomes);
        for (int i = 0; i <= chunk.getSectionIndex(Y); i++) section.read(data);
        r.check(ChunkRotation.cacheMisses() == misses + 1 && section.getBlockState(9, Y & 15, 4) == level.getBlockState(changed),
                "block edit did not invalidate rotated terrain");
        level.setBlock(changed, previous, 3);

        // Isolate a biome boundary in uniform air without editing the test world.
        LevelChunk air = new LevelChunk(level, chunk.getPos());
        var plains = biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);
        var desert = biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.DESERT);
        var palette = air.getSections()[0].getBiomes().recreate();
        for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++)
            palette.getAndSetUnchecked(x, y, z, x == 1 && z == 3 ? desert : plains);
        air.getSections()[0] = new LevelChunkSection(air.getSections()[0].getStates(), palette);
        var airPacket = new ClientboundLevelChunkWithLightPacket(air, level.getLightEngine(), null, null);
        for (int q = 1; q <= 3; q++) {
            var output = ChunkRotation.chunk(airPacket, air, q, 0, 0);
            var decoded = new LevelChunkSection(biomes);
            decoded.read(output.getChunkData().getReadBuffer());
            int x = q == 1 ? 0 : q == 2 ? 2 : 3;
            int z = q == 1 ? 1 : q == 2 ? 0 : 2;
            r.check(decoded.hasOnlyAir() && decoded.getNoiseBiome(x, 2, z).equals(desert)
                    && decoded.getNoiseBiome(1, 2, 3).equals(plains), "air biome rotation " + q);
        }
        r.finish(helper);
    }

    // ==================================================================================
    // 6. Mobs and items walking/flying over a turned edge or corner land on the real face.
    // ==================================================================================
    @GameTest(template = "empty", timeoutTicks = 400)
    public static void entitiesCrossEdgesAndCorners(GameTestHelper helper) {
        // This test manually advances a single crossing tick. Bring the remote
        // destinations up to entity-ticking status first, as the crossing ticket
        // normally does asynchronously over several world ticks.
        var level = helper.getLevel();
        var a = atlas();
        var destinations = new java.util.HashSet<net.minecraft.world.level.ChunkPos>();
        for (FaceCorner fc : faceCorners(a)) {
            for (int[] offsets : new int[][]{{0, 6}, {6, 0}, {0, 0}}) {
                BlockPos b = inside(a, fc, offsets[0], offsets[1]);
                int x = b.getX() + (offsets[0] == 0 ? fc.sideX().dx : 0);
                int z = b.getZ() + (offsets[1] == 0 ? fc.sideZ().dz : 0);
                var hit = Alias.resolve(a, x, z);
                if (hit != null) destinations.add(new net.minecraft.world.level.ChunkPos(hit.x() >> 4, hit.z() >> 4));
            }
        }
        awaitDestinations(helper, destinations);
    }

    private static void awaitDestinations(GameTestHelper helper, java.util.Set<net.minecraft.world.level.ChunkPos> destinations) {
        var level = helper.getLevel();
        var source = level.getChunkSource();
        boolean ready = true;
        for (var chunk : destinations) {
            source.addRegionTicket(Seam.CROSSING_TICKET, chunk, 2, chunk);
            if (!level.areEntitiesLoaded(chunk.toLong())
                    || !source.chunkMap.getDistanceManager().inEntityTickingRange(chunk.toLong())) ready = false;
        }
        if (!ready) {
            helper.runAfterDelay(1, () -> awaitDestinations(helper, destinations));
            return;
        }
        Report r = new Report("entitiesCrossEdgesAndCorners");
        Atlas a = atlas();
        for (FaceCorner fc : faceCorners(a)) {
            for (String how : new String[]{"x", "z", "diagonal"}) {
                Side s = how.equals("z") ? fc.sideZ() : fc.sideX();
                if (!how.equals("diagonal") && !turned(a, fc.face(), s)) continue;
                BlockPos b = inside(a, fc, how.equals("z") ? 6 : 0, how.equals("x") ? 6 : 0);
                load(level, b);
                ItemEntity item = new ItemEntity(level, b.getX() + 0.5, Y, b.getZ() + 0.5, new ItemStack(Items.STONE));
                level.addFreshEntity(item);
                double ox = item.getX(), oz = item.getZ();
                double ddx = (how.equals("z") ? 0 : fc.sideX().dx) * 0.9, ddz = (how.equals("x") ? 0 : fc.sideZ().dz) * 0.9;
                item.xo = ox;
                item.zo = oz;
                item.setPos(ox + ddx, Y, oz + ddz);
                item.setDeltaMovement(ddx, 0, ddz);
                boolean wasUnused = Alias.unused(a, (int) Math.floor(item.getX()), (int) Math.floor(item.getZ()));
                PlanetWrapHandler.onEntityTick(new EntityTickEvent.Post(item));
                String tag = fc.face() + " corner(" + fc.hx() + "," + fc.hz() + ") " + how;
                r.check(!item.isRemoved(), tag + ": item was removed instead of moved");
                r.check(a.sphere().faceAt(item.getX(), item.getZ()) != null, tag + ": item left on no face at " + item.getX() + "," + item.getZ());
                if (wasUnused) {
                    V3 before = a.sphere().point(ox, oz), after = a.sphere().point(item.getX(), item.getZ());
                    double d = Math.acos(Math.min(1, before.dot(after))) * a.sphere().radius();
                    r.check(d < 2.0, tag + ": moved " + d + " blocks on the real sphere for a 0.9-1.3 block step");
                    // velocity turned with it: still pointing away from where it came from
                    Vec3 vel = item.getDeltaMovement();
                    V3 ahead = a.sphere().point(item.getX() + vel.x, item.getZ() + vel.z);
                    double d2 = Math.acos(Math.min(1, before.dot(ahead))) * a.sphere().radius();
                    r.check(d2 > d, tag + ": velocity no longer points onward (" + d2 + " <= " + d + ")");
                }
                item.discard();
            }
        }
        r.finish(helper);
    }

    // ==================================================================================
    // 7. The east-west loop and walking over both poles still work.
    // ==================================================================================
    @GameTest(template = "empty", timeoutTicks = 1200)
    public static void seamAndPolesStillWork(GameTestHelper helper) {
        Report r = new Report("seamAndPolesStillWork");
        ServerLevel level = helper.getLevel();
        Atlas a = atlas();
        CubeSphere s = a.sphere();
        double[][] walks = {{10, 0, 1, 0}, {10, 5, 0, -1}, {4096, 5, 0, -1}, {-6000, 300, -1, 0}, {8000, 100, 0, -1}};
        int n = 0;
        for (double[] w : walks) {
            n++;
            FakePlayer p = FakePlayerFactory.get(level, new com.mojang.authlib.GameProfile(
                    java.util.UUID.nameUUIDFromBytes(("lap" + n).getBytes()), "lap" + n));
            p.moveTo(w[0], Y, w[1], 0, 0);
            Seam.forget(p);
            PlayerView v = Seam.view(p);
            V3 start = s.point(p.getX(), p.getZ()), prev = start;
            for (double t = 0.5; t <= a.circumference() + 200; t += 0.5) {
                ServerboundMovePlayerPacket pkt = new ServerboundMovePlayerPacket.Pos(w[0] + w[2] * t, Y, w[1] + w[3] * t, true);
                PacketFolding.foldMovePlayer(p, pkt);
                p.moveTo(pkt.getX(0), Y, pkt.getZ(0), p.getYRot(), 0);
                V3 now = s.point(p.getX(), p.getZ());
                double d = Math.acos(Math.min(1, prev.dot(now))) * s.radius();
                if (d > 0.6) r.check(false, "walk " + n + ": jump " + d + " at t=" + t);
                prev = now;
            }
            double back = Math.acos(Math.min(1, start.dot(prev))) * s.radius();
            r.check(Math.abs(back - 200) < 2, "walk " + n + ": after one full lap + 200 blocks, " + back + " blocks from start");
            Seam.forget(p);
        }
        r.finish(helper);
    }

    // ==================================================================================
    // 8. Terrain generation agrees across every edge and corner (real overworld generator).
    // ==================================================================================
    @GameTest(template = "empty", timeoutTicks = 2400)
    public static void terrainAgreesAcrossEdges(GameTestHelper helper) {
        Report r = new Report("terrainAgreesAcrossEdges");
        ServerLevel level = helper.getLevel();
        Atlas a = atlas();
        var access = level.registryAccess();
        Holder<NoiseGeneratorSettings> settings = access.registryOrThrow(Registries.NOISE_SETTINGS)
                .getHolderOrThrow(NoiseGeneratorSettings.OVERWORLD);
        RandomState rs = RandomState.create(access.asGetterLookup(), NoiseGeneratorSettings.OVERWORLD, 12345L);
        NoiseBasedChunkGenerator gen = new NoiseBasedChunkGenerator(
                new FixedBiomeSource(access.registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.PLAINS)), settings);
        LevelHeightAccessor height = LevelHeightAccessor.create(-64, 384);
        DensityFunction density = rs.router().finalDensity();

        // (a) exact: just past a band face's turned edge (away from corners) the preview density
        //     equals the real block's density, at every height. This checks the field itself,
        //     so it samples at block centres, which the edge map takes onto each other exactly.
        double offsetBefore = com.spacemod.worldgen.SphereNoise.SAMPLE_OFFSET;
        com.spacemod.worldgen.SphereNoise.SAMPLE_OFFSET = 0.5;
        int exact = 0;
        double worst = 0;
        for (Face f : new Face[]{Face.E1, Face.E2, Face.E3}) {
            for (Side sd : new Side[]{Side.NORTH, Side.SOUTH}) {
                Atlas.Edge e = a.edge(f, sd);
                for (int t = 64; t < a.size() - 64; t += 97) {
                    int x = a.x0(f) + t, z = sd == Side.NORTH ? a.z0(f) : a.z0(f) + a.size() - 1;
                    int qx = a.toCanonicalBlockX(x), qz = z + sd.dz;
                    int rx = a.toCanonicalBlockX(e.map().blockX(qx, qz)), rz = e.map().blockZ(qx, qz);
                    for (int y = -56; y <= 200; y += 16) {
                        double d1 = density.compute(new DensityFunction.SinglePointContext(qx, y, qz));
                        double d2 = density.compute(new DensityFunction.SinglePointContext(rx, y, rz));
                        worst = Math.max(worst, Math.abs(d1 - d2));
                        exact++;
                        r.check(Math.abs(d1 - d2) < 1e-6, f + " " + sd + " t=" + t + " y=" + y + ": preview density "
                                + d1 + " but real block (" + rx + "," + rz + ") has " + d2);
                    }
                }
            }
        }
        SpaceMod.LOGGER.info("[corner tests]   density at {} preview/real pairs: worst difference {}", exact, worst);
        com.spacemod.worldgen.SphereNoise.SAMPLE_OFFSET = offsetBefore;

        // (b) the surface steps across each edge no more than between neighbours on one face.
        //     Terrain only (no features), from vanilla's interpolated generator, for both sample
        //     offsets (0 = block corner, 0.5 = block centre) and two seeds: a fixed test seed and
        //     a hilly real world. Pass/fail applies to the offset in use.
        double keep = com.spacemod.worldgen.SphereNoise.SAMPLE_OFFSET;
        long[] seeds = {12345L, -8506312017220360397L};
        for (long seed : seeds) {
            RandomState seeded = RandomState.create(access.asGetterLookup(), NoiseGeneratorSettings.OVERWORLD, seed);
            for (double offset : new double[]{0.5, 0.0}) {
                com.spacemod.worldgen.SphereNoise.SAMPLE_OFFSET = offset;
                double[] across = new double[2], within = new double[2];
                int[] big3Across = new int[2], big3Within = new int[2], count = new int[2];
                for (Face f : Face.values()) {
                    for (Side sd : Side.values()) {
                        Atlas.Edge e = a.edge(f, sd);
                        int k = e.map().r != 0 ? 1 : 0; // 1 = turned edge, 0 = straight edge
                        for (int t = 0; t < a.size(); t += 23) {
                            int along = Math.min(t, a.size() - 1);
                            int x, z;
                            switch (sd) {
                                case EAST -> { x = a.x0(f) + a.size() - 1; z = a.z0(f) + along; }
                                case WEST -> { x = a.x0(f); z = a.z0(f) + along; }
                                case NORTH -> { x = a.x0(f) + along; z = a.z0(f); }
                                default -> { x = a.x0(f) + along; z = a.z0(f) + a.size() - 1; }
                            }
                            int bx = a.toCanonicalBlockX(x), bz = z;
                            int qx = a.toCanonicalBlockX(x + sd.dx), qz = z + sd.dz;
                            int nx = a.toCanonicalBlockX(e.map().blockX(qx, qz)), nz = e.map().blockZ(qx, qz);
                            int ix = a.toCanonicalBlockX(x - sd.dx), iz = z - sd.dz; // one step inward
                            int hb = gen.getBaseHeight(bx, bz, Heightmap.Types.OCEAN_FLOOR_WG, height, seeded);
                            int hn = gen.getBaseHeight(nx, nz, Heightmap.Types.OCEAN_FLOOR_WG, height, seeded);
                            int hi = gen.getBaseHeight(ix, iz, Heightmap.Types.OCEAN_FLOOR_WG, height, seeded);
                            across[k] += Math.abs(hb - hn);
                            within[k] += Math.abs(hb - hi);
                            if (Math.abs(hb - hn) >= 3) big3Across[k]++;
                            if (Math.abs(hb - hi) >= 3) big3Within[k]++;
                            count[k]++;
                        }
                    }
                }
                for (int k = 0; k < 2; k++) {
                    String kind = k == 1 ? "turned edges" : "straight edges";
                    double ma = across[k] / count[k], mw = within[k] / count[k];
                    SpaceMod.LOGGER.info("[corner tests]   seed {} offset {} {}: {} samples, mean step across {} vs inside {}; steps >= 3: {} across vs {} inside",
                            seed, offset, kind, count[k], String.format("%.3f", ma), String.format("%.3f", mw), big3Across[k], big3Within[k]);
                    if (offset == keep) {
                        r.check(ma <= mw * 1.25 + 0.05, "seed " + seed + " " + kind + ": mean step across " + ma + " vs " + mw + " inside");
                        r.check(big3Across[k] <= big3Within[k] * 2 + 5, "seed " + seed + " " + kind + ": " + big3Across[k] + " steps of 3+ across vs " + big3Within[k] + " inside");
                    }
                }
            }
        }
        com.spacemod.worldgen.SphereNoise.SAMPLE_OFFSET = keep;
        r.finish(helper);
    }

    // ==================================================================================
    // 9. Surface patches, freezing and patch density continue across turned edges.
    // ==================================================================================
    @GameTest(template = "empty", timeoutTicks = 1200)
    public static void surfacePatternsCrossEdges(GameTestHelper helper) {
        Report r = new Report("surfacePatternsCrossEdges");
        ServerLevel level = helper.getLevel();
        Atlas a = atlas();
        int c = Planets.get(net.minecraft.world.level.Level.OVERWORLD).circumference();
        var access = level.registryAccess();
        RandomState rs = RandomState.create(access.asGetterLookup(), NoiseGeneratorSettings.OVERWORLD, 12345L);
        int told = ((com.spacemod.worldgen.PlanetSurface) rs.surfaceSystem()).spacemod$circumference();
        r.check(told == c, "the Overworld's surface system was told circumference " + told + ", expected " + c);
        NormalNoise surface = rs.getOrCreateNoise(Noises.SURFACE);
        var frozenOcean = access.registryOrThrow(Registries.BIOME).getHolderOrThrow(net.minecraft.world.level.biome.Biomes.FROZEN_OCEAN).value();
        double sAcross = 0, sInside = 0, flatAcross = 0, iAcross = 0, iInside = 0;
        int freezeAcross = 0, freezeInside = 0, n = 0;
        for (Face f : Face.values()) {
            for (Side sd : Side.values()) {
                Atlas.Edge e = a.edge(f, sd);
                if (e.map().r == 0) continue; // turned edges only
                for (int t = 8; t < a.size() - 8; t += 7) {
                    int x, z;
                    switch (sd) {
                        case EAST -> { x = a.x0(f) + a.size() - 1; z = a.z0(f) + t; }
                        case WEST -> { x = a.x0(f); z = a.z0(f) + t; }
                        case NORTH -> { x = a.x0(f) + t; z = a.z0(f); }
                        default -> { x = a.x0(f) + t; z = a.z0(f) + a.size() - 1; }
                    }
                    int bx = a.toCanonicalBlockX(x), bz = z;
                    int qx = a.toCanonicalBlockX(x + sd.dx), qz = z + sd.dz;
                    int nx = a.toCanonicalBlockX(e.map().blockX(qx, qz)), nz = e.map().blockZ(qx, qz);
                    int ix = a.toCanonicalBlockX(x - sd.dx), iz = z - sd.dz;
                    double vb = com.spacemod.worldgen.SphereSurface.normal(surface, c, bx, bz, 1.0);
                    sAcross += Math.abs(vb - com.spacemod.worldgen.SphereSurface.normal(surface, c, nx, nz, 1.0));
                    sInside += Math.abs(vb - com.spacemod.worldgen.SphereSurface.normal(surface, c, ix, iz, 1.0));
                    flatAcross += Math.abs(surface.getValue(bx, 0, bz) - surface.getValue(nx, 0, nz));
                    BlockPos pb = new BlockPos(bx, 63, bz), pn = new BlockPos(nx, 63, nz), pi = new BlockPos(ix, 63, iz);
                    double ib = com.spacemod.worldgen.SphereSurface.simplex(com.spacemod.worldgen.SphereSurface.BIOME_INFO, pb, 0.2);
                    iAcross += Math.abs(ib - com.spacemod.worldgen.SphereSurface.simplex(com.spacemod.worldgen.SphereSurface.BIOME_INFO, pn, 0.2));
                    iInside += Math.abs(ib - com.spacemod.worldgen.SphereSurface.simplex(com.spacemod.worldgen.SphereSurface.BIOME_INFO, pi, 0.2));
                    boolean fb = frozenOcean.coldEnoughToSnow(pb);
                    if (fb != frozenOcean.coldEnoughToSnow(pn)) freezeAcross++;
                    if (fb != frozenOcean.coldEnoughToSnow(pi)) freezeInside++;
                    n++;
                }
            }
        }
        SpaceMod.LOGGER.info("[corner tests]   {} turned-edge samples. surface noise step across {} vs inside {} (vanilla flat sampling: {}); "
                        + "patch noise across {} vs inside {}; frozen-ocean freezing differs across {} vs inside {}",
                n, String.format("%.4f", sAcross / n), String.format("%.4f", sInside / n), String.format("%.4f", flatAcross / n),
                String.format("%.4f", iAcross / n), String.format("%.4f", iInside / n), freezeAcross, freezeInside);
        r.check(sAcross <= sInside * 1.5 + 1e-3 * n, "surface noise: step across " + sAcross / n + " vs " + sInside / n + " inside");
        r.check(iAcross <= iInside * 1.5 + 1e-3 * n, "patch noise: step across " + iAcross / n + " vs " + iInside / n + " inside");
        r.check(freezeAcross <= freezeInside * 2 + 5, "freezing differs across the edge " + freezeAcross + " times vs " + freezeInside + " inside");
        r.finish(helper);
    }

    /** Highest y with positive raw (not interpolated) final density, scanning down from {@code top}. */
    private static int rawTop(DensityFunction density, int x, int z, int top) {
        for (int y = top; y > -60; y--) {
            if (density.compute(new DensityFunction.SinglePointContext(x, y, z)) > 0) return y;
        }
        return -60;
    }

    // ==================================================================================
    // 10. Game logic across turned edges: water, redstone and mob pathfinding.
    // ==================================================================================

    /** One test spot per turned edge: block b on the face, then 4 steps straight over the edge. */
    private record EdgeSpot(String tag, Side side, BlockPos b, BlockPos[] over, BlockPos[] real) {}

    /**
     * Each spot gets its own height so spots on both sides of one edge can't touch, and each
     * test ({@code layer} 0-2) its own height within that, since game tests run side by side.
     */
    private static List<EdgeSpot> edgeSpots(Atlas a, int layer) {
        List<EdgeSpot> out = new ArrayList<>();
        int i = 0;
        for (FaceCorner fc : faceCorners(a)) {
            for (Side s : new Side[]{fc.sideX(), fc.sideZ()}) {
                if (!turned(a, fc.face(), s)) continue;
                int y = 64 + 3 * layer + 9 * i++; // each test 3 high, each spot 9: 24 spots reach y 277
                BlockPos b = (s.isX() ? inside(a, fc, 0, 8) : inside(a, fc, 8, 0)).atY(y);
                BlockPos[] over = new BlockPos[4];
                BlockPos[] real = new BlockPos[4];
                boolean ok = true;
                for (int k = 0; k < 4; k++) {
                    over[k] = b.relative(dir(s), k + 1);
                    Alias.Hit h = Alias.resolve(a, over[k].getX(), over[k].getZ());
                    if (h == null) { ok = false; break; }
                    real[k] = h.pos(y);
                }
                if (ok && y < 319) out.add(new EdgeSpot(fc.face() + " " + s + " @" + b.toShortString(), s, b, over, real));
            }
        }
        return out;
    }

    /** Chunks forced by these tests, counted, since the tests run side by side and share chunks. */
    private static final java.util.Map<Long, Integer> FORCED = new java.util.HashMap<>();

    /** Force-load (ticking) every chunk the spots use; returns them so the test can release them. */
    private static List<Long> forceChunks(ServerLevel level, List<EdgeSpot> spots) {
        java.util.Set<Long> mine = new java.util.LinkedHashSet<>();
        for (EdgeSpot sp : spots) {
            List<BlockPos> all = new ArrayList<>(List.of(sp.b(), sp.b().relative(dir(sp.side()).getOpposite(), 3)));
            all.addAll(List.of(sp.over()));
            all.addAll(List.of(sp.real()));
            for (BlockPos p : all) mine.add(net.minecraft.world.level.ChunkPos.asLong(p.getX() >> 4, p.getZ() >> 4));
        }
        for (long key : mine) {
            int n = FORCED.merge(key, 1, Integer::sum);
            if (n == 1) level.setChunkForced(net.minecraft.world.level.ChunkPos.getX(key), net.minecraft.world.level.ChunkPos.getZ(key), true);
        }
        return new ArrayList<>(mine);
    }

    private static void release(ServerLevel level, List<Long> forced) {
        for (long key : forced) {
            int n = FORCED.merge(key, -1, Integer::sum);
            if (n <= 0) {
                FORCED.remove(key);
                level.setChunkForced(net.minecraft.world.level.ChunkPos.getX(key), net.minecraft.world.level.ChunkPos.getZ(key), false);
            }
        }
    }

    /**
     * Runs {@code then} once every real chunk the spots use is loaded and ticking (scheduled
     * ticks only run there). In a new test world the chunks are still being generated.
     */
    private static void whenTicking(GameTestHelper helper, ServerLevel level, List<EdgeSpot> spots, Runnable then) {
        java.util.Set<Long> need = new java.util.HashSet<>();
        for (EdgeSpot sp : spots) {
            need.add(net.minecraft.world.level.ChunkPos.asLong(sp.b().getX() >> 4, sp.b().getZ() >> 4));
            for (BlockPos p : sp.real()) need.add(net.minecraft.world.level.ChunkPos.asLong(p.getX() >> 4, p.getZ() >> 4));
        }
        // The game-test server runs ticks back to back after a slow test, which leaves no time
        // between ticks for chunk loading. So load the chunks here, running the server's chunk
        // tasks ourselves until they are ticking (at most a minute).
        long t0 = System.nanoTime();
        var source = level.getChunkSource();
        for (long c : need) {
            int cx = net.minecraft.world.level.ChunkPos.getX(c), cz = net.minecraft.world.level.ChunkPos.getZ(c);
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) level.getChunk(cx + dx, cz + dz);
        }
        while (!need.stream().allMatch(source::isPositionTicking) && System.nanoTime() - t0 < 60_000_000_000L) {
            if (!source.pollTask()) Thread.onSpinWait();
        }
        SpaceMod.LOGGER.info("[corner tests]   {} chunks loaded in {} ms, ticking: {}", need.size(),
                (System.nanoTime() - t0) / 1_000_000, need.stream().allMatch(source::isPositionTicking));
        // entities (needed before block ticks run) load during normal ticks
        int[] polls = {0};
        Runnable[] poll = new Runnable[1];
        poll[0] = () -> {
            boolean ready = need.stream().allMatch(c -> source.isPositionTicking(c) && level.areEntitiesLoaded(c));
            if (ready) {
                SpaceMod.LOGGER.info("[corner tests]   chunks ready after {} ticks", polls[0]);
                then.run();
            } else if (++polls[0] > 1000) {
                helper.fail("chunks never started ticking");
            } else {
                helper.runAfterDelay(1, poll[0]);
            }
        };
        helper.runAfterDelay(1, poll[0]);
    }

    /**
     * Clears the spot: every channel block and its neighbours, from the floor to 1 above.
     * The game-test world is kept between runs, so earlier runs can leave blocks (or water) here.
     */
    private static void clear(ServerLevel level, EdgeSpot sp) {
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int k = -3; k <= 5; k++) {
            BlockPos p = k <= 0 ? sp.b().relative(dir(sp.side()).getOpposite(), -k)
                    : k <= 4 ? sp.real()[k - 1] : sp.over()[3].relative(dir(sp.side())); // past the end: aliased
            for (int dy = -1; dy <= 1; dy++) { // own 3 layers only: the other tests build right above
                BlockPos q = p.above(dy);
                level.setBlock(q, air, 2 | 16);
                for (Direction d : Direction.Plane.HORIZONTAL) level.setBlock(q.relative(d), air, 2 | 16);
            }
        }
    }

    @GameTest(template = "empty", timeoutTicks = 6000, batch = "edge_logic")
    public static void waterFlowsAcrossEdges(GameTestHelper helper) {
        Report r = new Report("waterFlowsAcrossEdges");
        ServerLevel level = helper.getLevel();
        List<EdgeSpot> spots = edgeSpots(atlas(), 0);
        r.check(!spots.isEmpty(), "no turned edges found");
        List<Long> forced = forceChunks(level, spots);
        whenTicking(helper, level, spots, () -> {
            helper.runAfterDelay(10, () -> {
                for (EdgeSpot sp : spots) {
                    clear(level, sp);
                    // a channel written from the face side, through the edge: floor, walls, closed at both ends
                    BlockState stone = Blocks.STONE.defaultBlockState(), glass = Blocks.GLASS.defaultBlockState();
                    Direction fwd = dir(sp.side());
                    List<BlockPos> run = new ArrayList<>(List.of(sp.b()));
                    run.addAll(List.of(sp.over()));
                    for (BlockPos p : run) {
                        level.setBlock(p.below(), stone, 3);
                        level.setBlock(p.relative(fwd.getClockWise()), glass, 3);
                        level.setBlock(p.relative(fwd.getCounterClockWise()), glass, 3);
                    }
                    level.setBlock(sp.b().relative(fwd.getOpposite()), glass, 3);
                    // closed at the far end too: water pouring off it would land in another spot's channel
                    level.setBlock(sp.over()[3].relative(fwd), glass, 3);
                    level.setBlock(sp.b(), Blocks.WATER.defaultBlockState(), 3);
                }
            });
            helper.runAfterDelay(80, () -> {
                for (EdgeSpot sp : spots) {
                    r.check(level.getBlockState(sp.real()[0].below()).is(Blocks.STONE), sp.tag() + ": floor didn't land on the real block over the edge");
                    for (int k = 0; k < 3; k++) {
                        var f = level.getFluidState(sp.real()[k]);
                        r.check(f.is(net.minecraft.tags.FluidTags.WATER) && f.getAmount() == 7 - k,
                                sp.tag() + ": real block " + (k + 1) + " over the edge has " + f.getType() + " amount " + f.getAmount() + ", expected water " + (7 - k));
                    }
                }
                // diagnostics for spots whose water is wrong
                int dumped = 0;
                for (EdgeSpot sp : spots) {
                    boolean bad = level.getFluidState(sp.real()[2]).getAmount() != 5;
                    if (!bad || dumped >= 3) continue;
                    dumped++;
                    Alias.Hit h0 = Alias.resolve(atlas(), sp.over()[0].getX(), sp.over()[0].getZ());
                    StringBuilder sb = new StringBuilder((bad ? "BAD " : "good ") + sp.tag() + " turns " + (h0 == null ? "?" : h0.turns()) + ":");
                    for (int k = 0; k < 4; k++) {
                        BlockPos p = sp.real()[k];
                        sb.append("\n   real[").append(k).append("] ").append(p.toShortString()).append(' ').append(level.getBlockState(p));
                        for (Direction d : Direction.Plane.HORIZONTAL) {
                            BlockPos n = p.relative(d);
                            sb.append("\n      ").append(d).append(' ').append(n.toShortString())
                                    .append(Alias.unused(atlas(), n.getX(), n.getZ()) ? " (unused)" : "").append(' ').append(level.getBlockState(n));
                        }
                        sb.append("\n      below ").append(level.getBlockState(p.below()))
                                .append("  above ").append(level.getBlockState(p.above())).append("  2 above ").append(level.getBlockState(p.above(2)));
                    }
                    SpaceMod.LOGGER.info("[corner tests]   water diag {}", sb);
                }
                // take the source away: the water over the edge must drain (its ticks must run)
                for (EdgeSpot sp : spots) level.setBlock(sp.b(), Blocks.AIR.defaultBlockState(), 3);
            });
            helper.runAfterDelay(160, () -> {
                for (EdgeSpot sp : spots) {
                    for (int k = 0; k < 3; k++) {
                        r.check(level.getFluidState(sp.real()[k]).isEmpty(), sp.tag() + ": water " + (k + 1) + " over the edge didn't drain");
                    }
                    clear(level, sp);
                }
                release(level, forced);
                r.finish(helper);
            });
        });
    }

    @GameTest(template = "empty", timeoutTicks = 6000, batch = "edge_logic")
    public static void redstoneAcrossEdges(GameTestHelper helper) {
        Report r = new Report("redstoneAcrossEdges");
        ServerLevel level = helper.getLevel();
        List<EdgeSpot> spots = edgeSpots(atlas(), 1);
        r.check(!spots.isEmpty(), "no turned edges found");
        List<Long> forced = forceChunks(level, spots);
        whenTicking(helper, level, spots, () -> {
            BlockState lamp = Blocks.REDSTONE_LAMP.defaultBlockState();
            var LIT = net.minecraft.world.level.block.RedstoneLampBlock.LIT;
            helper.runAfterDelay(10, () -> {
                for (EdgeSpot sp : spots) {
                    clear(level, sp);
                    level.setBlock(sp.over()[0], lamp, 3); // lamp right over the edge
                }
            });
            helper.runAfterDelay(15, () -> {
                for (EdgeSpot sp : spots) level.setBlock(sp.b(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
            });
            helper.runAfterDelay(30, () -> {
                for (EdgeSpot sp : spots) {
                    r.check(level.getBlockState(sp.real()[0]).is(Blocks.REDSTONE_LAMP), sp.tag() + ": lamp not on the real block over the edge");
                    r.check(level.getBlockState(sp.real()[0]).getOptionalValue(LIT).orElse(false),
                            sp.tag() + ": lamp over the edge not lit by the redstone block on the face");
                }
                for (EdgeSpot sp : spots) level.setBlock(sp.b(), Blocks.AIR.defaultBlockState(), 3);
            });
            helper.runAfterDelay(50, () -> {
                for (EdgeSpot sp : spots) {
                    r.check(!level.getBlockState(sp.real()[0]).getOptionalValue(LIT).orElse(true),
                            sp.tag() + ": lamp over the edge stayed lit after the power was removed");
                    // now a wire line: redstone block on the face, wire right over the edge, lamp after it
                    level.setBlock(sp.over()[0], Blocks.AIR.defaultBlockState(), 3);
                    level.setBlock(sp.over()[0].below(), Blocks.STONE.defaultBlockState(), 3);
                    level.setBlock(sp.over()[0], Blocks.REDSTONE_WIRE.defaultBlockState(), 3);
                    level.setBlock(sp.over()[1], lamp, 3);
                    level.setBlock(sp.b(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
                }
            });
            helper.runAfterDelay(70, () -> {
                for (EdgeSpot sp : spots) {
                    BlockState w = level.getBlockState(sp.real()[0]);
                    r.check(w.is(Blocks.REDSTONE_WIRE) && w.getValue(net.minecraft.world.level.block.RedStoneWireBlock.POWER) == 15,
                            sp.tag() + ": wire over the edge is " + w + ", expected power 15");
                    r.check(level.getBlockState(sp.real()[1]).getOptionalValue(LIT).orElse(false),
                            sp.tag() + ": lamp after the wire over the edge not lit");
                    level.setBlock(sp.b(), Blocks.AIR.defaultBlockState(), 3);
                }
            });
            helper.runAfterDelay(90, () -> {
                for (EdgeSpot sp : spots) {
                    BlockState w = level.getBlockState(sp.real()[0]);
                    r.check(w.is(Blocks.REDSTONE_WIRE) && w.getValue(net.minecraft.world.level.block.RedStoneWireBlock.POWER) == 0,
                            sp.tag() + ": wire over the edge still powered after the source was removed: " + w);
                    r.check(!level.getBlockState(sp.real()[1]).getOptionalValue(LIT).orElse(true),
                            sp.tag() + ": lamp after the wire stayed lit after the source was removed");
                    clear(level, sp);
                }
                release(level, forced);
                r.finish(helper);
            });
        });
    }

    @GameTest(template = "empty", timeoutTicks = 6000, batch = "edge_logic")
    public static void mobsPathAcrossEdges(GameTestHelper helper) {
        Report r = new Report("mobsPathAcrossEdges");
        ServerLevel level = helper.getLevel();
        List<EdgeSpot> spots = edgeSpots(atlas(), 2);
        r.check(!spots.isEmpty(), "no turned edges found");
        List<Long> forced = forceChunks(level, spots);
        whenTicking(helper, level, spots, () -> {
            helper.runAfterDelay(10, () -> {
                for (EdgeSpot sp : spots) {
                    clear(level, sp);
                    // a walkway: 3 blocks on the face, 4 over the edge (written through the edge)
                    for (int k = 0; k <= 3; k++) level.setBlock(sp.b().relative(dir(sp.side()).getOpposite(), k).below(), Blocks.STONE.defaultBlockState(), 3);
                    for (BlockPos o : sp.over()) level.setBlock(o.below(), Blocks.STONE.defaultBlockState(), 3);
                    // the region a mob plans in must show the real walkway over the edge
                    var region = new net.minecraft.world.level.PathNavigationRegion(level, sp.b().offset(-16, -4, -16), sp.b().offset(16, 4, 16));
                    for (int k = 0; k < 4; k++) {
                        r.check(region.getBlockState(sp.over()[k].below()).is(Blocks.STONE),
                                sp.tag() + ": path region shows " + region.getBlockState(sp.over()[k].below()) + " under step " + (k + 1) + " over the edge");
                    }
                    var zombie = net.minecraft.world.entity.EntityType.ZOMBIE.create(level);
                    if (zombie == null) { r.check(false, "no zombie"); continue; }
                    BlockPos start = sp.b().relative(dir(sp.side()).getOpposite(), 2);
                    zombie.moveTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5, 0, 0);
                    zombie.setOnGround(true); // never ticked: ground navigation only plans from the ground
                    var path = zombie.getNavigation().createPath(sp.over()[3], 0);
                    r.check(path != null && path.canReach(), sp.tag() + ": no path over the edge (" + (path == null ? "null" : "ends at " + path.getTarget() + ", reach " + path.canReach()) + ")");
                    // same walk, but the target given as the real block (how a mob's AI sees a player there)
                    zombie.getNavigation().stop();
                    var path2 = zombie.getNavigation().createPath(sp.real()[3], 0);
                    r.check(path2 != null && path2.canReach(), sp.tag() + ": no path to the real target " + sp.real()[3].toShortString()
                            + " (" + (path2 == null ? "null" : "ends at " + path2.getTarget() + ", reach " + path2.canReach()) + ")");
                    zombie.discard();
                    clear(level, sp);
                }
                release(level, forced);
                r.finish(helper);
            });
        });
    }
}
