package com.spacemod.seam;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.Atlas.Side;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.Planet;
import com.spacemod.planet.RigidMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;

/**
 * Server-side view of the unused parts of the plane next to turned cube edges.
 *
 * The real blocks of every face are stored once, on that face. But vanilla game logic and
 * collision look at the block "next to" a block by plain X/Z: next to a turned edge that lands
 * in an unused area of the plane. {@link #resolve} answers with the real block over that edge
 * (turned the right way), so water, redstone, pistons, collision and so on see the same
 * neighbour the player sees. Writes there go to the real block.
 *
 * Near a corner the answer uses a fixed rule (players' views use their divider instead):
 * cross the edge that is overshot the most first (ties: east/west first). Players' own
 * collision uses their own view ({@link #forPlayer}), so it always matches their screen.
 */
public final class Alias {
    private Alias() {}

    /** Only positions within this many blocks of a face are answered. */
    public static final double MAX_DISTANCE = 64.0;

    /** The real block for an unused-area block, and the quarter turns from its frame to the real one. */
    public record Hit(int x, int z, int turns) {
        public BlockPos pos(int y) {
            return new BlockPos(x, y, z);
        }
    }

    @Nullable
    public static Atlas atlas(Level level) {
        Planet p = Seam.planet(level);
        return p == null ? null : Atlas.of(p.circumference());
    }

    public static boolean unused(Atlas a, int bx, int bz) {
        return Seam.foldableZ(bz) && a.sphere().faceAt(bx + 0.5, bz + 0.5) == null;
    }

    /** Faces are chunk-aligned, so a chunk is either all real or all unused. */
    public static boolean unusedChunk(Atlas a, int cx, int cz) {
        return unused(a, cx * 16 + 8, cz * 16 + 8);
    }

    /** Static answer (used by game logic and non-player collision). Null if real or too far. */
    @Nullable
    public static Hit resolve(Atlas a, int bx, int bz) {
        if (!unused(a, bx, bz)) return null;
        double x = bx + 0.5, z = bz + 0.5;
        Face face = null;
        double best = Double.MAX_VALUE;
        for (Face f : Face.values()) {
            double hx = a.toHomeX(f, x), d = 0;
            for (Side s : Side.values()) d = Math.max(d, a.overshoot(f, s, hx, z));
            if (d < best) {
                best = d;
                face = f;
            }
        }
        if (face == null || best > MAX_DISTANCE) return null;
        double hx = a.toHomeX(face, x), hz = z;
        RigidMap acc = RigidMap.IDENTITY;
        for (int step = 0; step < 3; step++) {
            Side sx = a.overshoot(face, Side.EAST, hx, hz) > 0 ? Side.EAST : a.overshoot(face, Side.WEST, hx, hz) > 0 ? Side.WEST : null;
            Side sz = a.overshoot(face, Side.NORTH, hx, hz) > 0 ? Side.NORTH : a.overshoot(face, Side.SOUTH, hx, hz) > 0 ? Side.SOUTH : null;
            if (sx == null && sz == null) break;
            Side cross = sx != null && sz != null
                    ? (a.overshoot(face, sx, hx, hz) >= a.overshoot(face, sz, hx, hz) ? sx : sz)
                    : (sx != null ? sx : sz);
            Atlas.Edge e = a.edge(face, cross);
            double nx = e.map().x(hx, hz), nz = e.map().z(hx, hz);
            hx = nx;
            hz = nz;
            acc = e.map().after(acc);
            face = e.to();
        }
        return new Hit(a.toCanonicalBlockX((int) Math.floor(hx)), (int) Math.floor(hz), acc.r);
    }

    /**
     * A player's answer: the block their own screen shows there. The unused-area block is placed
     * relative to the player's real face, drawn into their view, and looked up in their chart.
     */
    @Nullable
    public static Hit forPlayer(PlayerView v, int bx, int bz) {
        if (!unused(v.atlas, bx, bz)) return null;
        Chart.Placement own = v.chart.placePoint(v.clientX, v.clientZ);
        RigidMap toClient = own.clientToHome().inverse();
        int hx = (int) Math.floor(v.atlas.toHomeX(own.face(), bx + 0.5));
        int cx = toClient.blockX(hx, bz), cz = toClient.blockZ(hx, bz);
        Chart.Placement there = v.chart.placePoint(cx + 0.5, cz + 0.5);
        if (there.crossings() >= 3) return resolve(v.atlas, bx, bz);
        RigidMap m = there.clientToHome();
        int rx = m.blockX(cx, cz), rz = m.blockZ(cx, cz);
        return new Hit(v.atlas.toCanonicalBlockX(rx), rz, m.r - own.clientToHome().r);
    }

    /**
     * The real block for an unused position, only if its chunk is already loaded (for readers
     * that must never load chunks, like mob pathfinding). Null if the position is real or the
     * real chunk isn't loaded.
     */
    @Nullable
    public static net.minecraft.world.level.block.state.BlockState loadedBlock(Level level, BlockPos pos) {
        Hit h = loadedHit(level, pos);
        if (h == null) return null;
        var chunk = level.getChunkSource().getChunkNow(h.x() >> 4, h.z() >> 4);
        if (chunk == null) return null;
        return chunk.getBlockState(h.pos(pos.getY())).rotate(ChunkRotation.rotation(-h.turns()));
    }

    /** Fluid version of {@link #loadedBlock}. */
    @Nullable
    public static net.minecraft.world.level.material.FluidState loadedFluid(Level level, BlockPos pos) {
        Hit h = loadedHit(level, pos);
        if (h == null) return null;
        var chunk = level.getChunkSource().getChunkNow(h.x() >> 4, h.z() >> 4);
        return chunk == null ? null : chunk.getFluidState(h.pos(pos.getY()));
    }

    @Nullable
    private static Hit loadedHit(Level level, BlockPos pos) {
        if (!(level instanceof net.minecraft.server.level.ServerLevel)) return null;
        Atlas a = atlas(level);
        if (a == null) return null;
        int half = a.size() / 2, z = pos.getZ();
        if (z >= -half && z < half) return null; // the band is never unused
        return resolve(a, pos.getX(), z);
    }
}
