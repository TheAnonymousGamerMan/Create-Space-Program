package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.compat.SableAdapter;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.PlanetFrame;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bringing an unloaded spacecraft back to a player: short-lived chunk tickets wake the chunk(s)
 * Sable holds it in; when it loads, it is set down next to the player (stopped, engines off)
 * instead of being moved along its orbit. Nothing else along its route is loaded.
 */
public final class Recovery {
    private Recovery() {}

    /** Expires by itself after 30 s. */
    public static final TicketType<ChunkPos> TICKET = TicketType.create("spacemod_recover", Comparator.comparingLong(ChunkPos::toLong), 600);

    public record Request(UUID ship, UUID player, BlockPos target, long deadline, List<ChunkPos> chunks) {}

    private static final Map<UUID, Request> PENDING = new ConcurrentHashMap<>();

    /** Starts a recovery; returns a message for the player. */
    public static String start(ServerPlayer player, SpacecraftRegistry.Entry e) {
        ServerLevel level = player.serverLevel();
        if (!level.dimension().location().toString().equals(e.dimension)) return "That ship is in " + e.dimension + "; go there first.";
        BlockPos target = player.blockPosition().relative(player.getDirection(), 8);
        int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING, target.getX(), target.getZ());
        target = new BlockPos(target.getX(), Math.max(ground + 4, target.getY()), target.getZ());
        // already loaded: move it right away
        SubLevelPhysicsSystem system = SubLevelPhysicsSystem.get(level);
        if (system != null) {
            for (var sub : dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(level).getAllSubLevels()) {
                if (sub instanceof ServerSubLevel s && s.getUniqueId().equals(e.id) && !s.isRemoved()) {
                    Craft c = Flight.craft(s);
                    if (c != null) arrive(system, level, Flight.frame(level), s, c, new Request(e.id, player.getUUID(), target, 0, List.of()));
                    return "Ship " + e.shortId() + " was loaded; moved it next to you.";
                }
            }
        }
        List<ChunkPos> chunks = new ArrayList<>();
        if (e.holdingChunk != null) chunks.add(e.holdingChunk);
        if (e.pointerChunk != null && !chunks.contains(e.pointerChunk)) chunks.add(e.pointerChunk);
        ChunkPos last = new ChunkPos((int) Math.floor(e.x) >> 4, (int) Math.floor(e.z) >> 4);
        if (!chunks.contains(last)) chunks.add(last);
        for (ChunkPos cp : chunks) level.getChunkSource().addRegionTicket(TICKET, cp, 2, cp, true);
        PENDING.put(e.id, new Request(e.id, player.getUUID(), target, level.getGameTime() + 400, chunks));
        SpaceMod.LOGGER.info("[flight] recovering ship {} for {}: waking chunk(s) {}", e.shortId(), player.getGameProfile().getName(), chunks);
        return "Waking ship " + e.shortId() + " (held in chunk" + (chunks.size() > 1 ? "s " : " ") + chunks + "); it will be set down next to you.";
    }

    static Request take(UUID ship) {
        return PENDING.remove(ship);
    }

    /** The ship loaded: put it next to the player, stopped, in physics mode. */
    static void arrive(SubLevelPhysicsSystem system, ServerLevel level, PlanetFrame pf, ServerSubLevel ship, Craft c, Request rq) {
        for (ChunkPos cp : rq.chunks()) level.getChunkSource().removeRegionTicket(TICKET, cp, 2, cp, true);
        BlockPos t = rq.target();
        Flight.place(system, ship, new Vector3d(t.getX() + 0.5, t.getY(), t.getZ() + 0.5), ship.logicalPose().orientation(), new Vector3d());
        if (pf != null) SableAdapter.setHome(ship, pf.sphere.faceOrExtension(t.getX() + 0.5, t.getZ() + 0.5));
        c.mode = Craft.Mode.PHYSICS;
        c.railsState = null;
        c.throttle = 0;
        c.bias = D3.ZERO;
        c.lastOmega = D3.ZERO;
        c.pendingTurn = D3.ZERO;
        c.patch = null;
        Flight.clearTag(ship);
        ServerPlayer p = level.getServer().getPlayerList().getPlayer(rq.player());
        if (p != null) p.sendSystemMessage(Component.literal("Ship " + ship.getUniqueId().toString().substring(0, 8) + " recovered next to you."));
        SpaceMod.LOGGER.info("[flight] ship {} recovered to {} {} {}", ship.getUniqueId(), t.getX(), t.getY(), t.getZ());
    }

    static void tick(ServerLevel level) {
        long now = level.getGameTime();
        PENDING.values().removeIf(rq -> {
            if (now < rq.deadline()) return false;
            for (ChunkPos cp : rq.chunks()) level.getChunkSource().removeRegionTicket(TICKET, cp, 2, cp, true);
            ServerPlayer p = level.getServer().getPlayerList().getPlayer(rq.player());
            if (p != null) p.sendSystemMessage(Component.literal("Ship " + rq.ship().toString().substring(0, 8)
                    + " didn't load from chunk(s) " + rq.chunks() + " within 20 s."));
            SpaceMod.LOGGER.warn("[flight] recovery of ship {} timed out (chunks {})", rq.ship(), rq.chunks());
            return true;
        });
    }
}
