package com.spacemod.seam;

import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.RigidMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Seamless round planets.
 *
 * The server keeps every block, entity and chunk at its one real (canonical) position. Each
 * player has a {@link PlayerView}: a {@link com.spacemod.planet.Chart} that lays the cube sphere
 * out flat around them, as their client sees it. Positions sent to a client are rewritten into
 * that layout (turned and shifted as needed); positions a client sends are mapped back
 * ({@link PacketFolding}). When the player crosses the east-west seam, any cube edge or a corner,
 * the server moves their real position silently ({@link #transfer}); the client keeps walking a
 * straight line and never sees a teleport.
 *
 * Only positions with |Z| below {@link #FOLD_LIMIT} are touched: Sable keeps ship blocks in a
 * "plot grid" ~20 million blocks out, which must never be folded.
 */
public final class Seam {
    private Seam() {}

    /** Positions with |Z| at or beyond this are never folded (Sable plot grid, etc.). */
    public static final double FOLD_LIMIT = 1_000_000.0;

    /** Loading ticket on real chunks a player sees across a seam/edge (one per player per chunk). */
    /** Players who were sent chunks this tick (entities there may need pairing; see ChunkMapMixin). */
    public static final java.util.Set<ServerPlayer> CHUNKS_SENT = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    /** Short ticket on the real chunk an entity is about to cross into (2 s). */
    public static final TicketType<net.minecraft.world.level.ChunkPos> CROSSING_TICKET =
            TicketType.create("spacemod_crossing", java.util.Comparator.comparingLong(net.minecraft.world.level.ChunkPos::toLong), 40);

    public static final TicketType<Integer> CHART_TICKET = TicketType.create("spacemod_chart", Integer::compareTo);

    /** Keyed by player object: a respawn creates a new ServerPlayer, which starts a new view. */
    private static final Map<ServerPlayer, PlayerView> VIEWS = Collections.synchronizedMap(new WeakHashMap<>());

    @Nullable
    public static Planet planet(Level level) {
        return Planets.round(level.dimension());
    }

    public static boolean foldableZ(double z) {
        return Math.abs(z) < FOLD_LIMIT;
    }

    /** The player's view of their current planet, created on first use; null off round planets. */
    @Nullable
    public static PlayerView view(ServerPlayer player) {
        Planet planet = planet(player.level());
        if (planet == null) {
            VIEWS.remove(player);
            return null;
        }
        PlayerView v = VIEWS.get(player);
        if (v == null || v.level != player.level()) {
            v = new PlayerView(player.serverLevel(), planet, player.getX(), player.getZ());
            VIEWS.put(player, v);
        }
        return v;
    }

    /** The view if one exists already (never creates one). */
    @Nullable
    public static PlayerView existingView(ServerPlayer player) {
        PlayerView v = VIEWS.get(player);
        return v != null && v.level == player.level() ? v : null;
    }

    public static void forget(ServerPlayer player) {
        VIEWS.remove(player);
    }

    /**
     * Rigidly moves an entity and everything riding it on the server only: the point
     * (fromX, fromZ) goes to (toX, toZ) and directions turn by {@code turns} quarter turns
     * (east -> south). Players' anti-cheat bookkeeping moves with them, so nothing is sent and
     * nothing is rejected.
     */
    public static void transfer(Entity root, double fromX, double fromZ, double toX, double toZ, int turns) {
        RigidMap rot = new RigidMap(turns, 0, 0);
        for (Entity e : root.getSelfAndPassengers().toList()) {
            double[] p = move(rot, fromX, fromZ, toX, toZ, e.getX(), e.getZ());
            double[] o = move(rot, fromX, fromZ, toX, toZ, e.xo, e.zo);
            double[] old = move(rot, fromX, fromZ, toX, toZ, e.xOld, e.zOld);
            e.setPos(p[0], e.getY(), p[1]);
            e.xo = o[0];
            e.zo = o[1];
            e.xOld = old[0];
            e.zOld = old[1];
            if (turns != 0) {
                float d = 90.0F * turns;
                e.setYRot(e.getYRot() + d);
                e.yRotO += d;
                e.setYHeadRot(e.getYHeadRot() + d);
                if (e instanceof net.minecraft.world.entity.LivingEntity living) {
                    living.yBodyRot += d;
                    living.yBodyRotO += d;
                    living.yHeadRotO += d;
                }
                Vec3 v = e.getDeltaMovement();
                e.setDeltaMovement(rot.dx(v.x, v.z), v.y, rot.dz(v.x, v.z));
            }
            if (e instanceof ServerPlayer player && player.connection instanceof SeamListener listener) {
                listener.spacemod$transform(rot, fromX, fromZ, toX, toZ);
            }
        }
    }

    /** p -> to + R(p - from). */
    static double[] move(RigidMap rot, double fromX, double fromZ, double toX, double toZ, double x, double z) {
        double dx = x - fromX, dz = z - fromZ;
        return new double[]{toX + rot.dx(dx, dz), toZ + rot.dz(dx, dz)};
    }

    public static int wrapChunkX(int chunkX, int chunks) {
        int half = chunks / 2;
        return Math.floorMod(chunkX + half, chunks) - half;
    }

    /** True for an entity that is a player or carries one (moved by their packets, not by ticks). */
    public static boolean carriesPlayer(Entity root) {
        return root.getSelfAndPassengers().anyMatch(e -> e instanceof ServerPlayer);
    }

    /** Re-runs chunk tracking for a player (after their layout was reset). */
    public static void refreshChunks(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        // Scheduled from a position packet: by the time it runs the player may have respawned
        // (a new ServerPlayer replaces this one) or changed dimension, and vanilla's chunk tracking
        // no longer knows this object (DistanceManager.removePlayer would throw).
        if (player.isRemoved() || player.hasDisconnected()
                || player.server.getPlayerList().getPlayer(player.getUUID()) != player
                || !level.players().contains(player)) return;
        level.getChunkSource().chunkMap.move(player);
    }
}
