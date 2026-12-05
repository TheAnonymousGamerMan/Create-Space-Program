package com.spacemod.space;

import com.spacemod.SpaceMod;
import dev.ryanhcode.sable.Sable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityMountEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Joining a world while seated on a ship that isn't loaded. Vanilla puts the player back on their
 * saved seat entity, which lives in Sable's plot space (millions of blocks out), and the chunks
 * then load around that spot, not around the ship, so the ship never loads; Create then finds no
 * seat block under the seat and drops the player into the void. Nov 28: quit on a Moon escape
 * trajectory, rejoined floating at 20481032 128 20481032 with "Waiting for chunk".
 *
 * Here, when a player mounts a seat in plot space whose ship isn't loaded, the chunks where the
 * player really was (their saved world position, which is where the ship was held) are loaded
 * with a ticket, and if Create dropped them meanwhile they are sat back down on the same seat
 * once it is there. If the ship still hasn't come after 10 s, they are put back at that world
 * position rather than left in the void.
 */
public final class RejoinSeat {
    private RejoinSeat() {}

    private static final TicketType<ChunkPos> TICKET = TicketType.create("spacemod_rejoin_seat", Comparator.comparingLong(ChunkPos::toLong), 40);
    private static final double PLOT_SPACE = 10_000_000; // Sable's plots are far out (about 20 million)
    private static final int WAIT_TICKS = 200;

    private record Pending(ServerLevel level, BlockPos seat, double wx, double wy, double wz, ChunkPos chunk, long deadline) {}

    private static final Map<UUID, Pending> PENDING = new HashMap<>();

    @SubscribeEvent
    public static void onMount(EntityMountEvent event) {
        if (!event.isMounting() || !(event.getEntityMounting() instanceof ServerPlayer player)) return;
        Entity seat = event.getEntityBeingMounted();
        if (seat == null || !(player.level() instanceof ServerLevel level)) return;
        if (Math.abs(seat.getX()) < PLOT_SPACE && Math.abs(seat.getZ()) < PLOT_SPACE) return;
        if (Sable.HELPER.getContaining(level, seat.getX(), seat.getZ()) != null) return; // its ship is here
        double wx = player.getX(), wy = player.getY(), wz = player.getZ();
        if (Math.abs(wx) >= PLOT_SPACE || Math.abs(wz) >= PLOT_SPACE) return; // no world position to go by
        ChunkPos chunk = new ChunkPos(BlockPos.containing(wx, 0, wz));
        // Don't get on yet (Nov 28 16:42): riding the saved seat puts the player in Sable's storage
        // before the ship exists there, vanilla then loads and generates ordinary chunks at the
        // ship's storage, and when the ship loads its storage is taken: blocks without block
        // entities (no Flight Computer, nothing breakable). Vanilla drops the old seat entity;
        // the player stays at their world position and is sat down again once the ship is here.
        event.setCanceled(true);
        PENDING.put(player.getUUID(), new Pending(level, BlockPos.containing(seat.getX(), seat.getY(), seat.getZ()), wx, wy, wz, chunk,
                level.getGameTime() + WAIT_TICKS));
        level.getChunkSource().addRegionTicket(TICKET, chunk, 3, chunk, true);
        SpaceMod.LOGGER.info("[rejoin seat] {} would sit on a seat at {} whose ship isn't loaded: kept off it, loading the chunks round {} {} {} where they were",
                player.getGameProfile().getName(), BlockPos.containing(seat.getX(), seat.getY(), seat.getZ()).toShortString(),
                Math.round(wx), Math.round(wy), Math.round(wz));
    }

    /** Players who joined standing in plot space (not seated): checked once their seat had its chance. */
    private static final Map<UUID, Long> STRANDED_CHECK = new HashMap<>();

    // ------------------------------------------------------------------ back on your own seat

    /**
     * Quit seated on a ship: which ship and which seat, kept with the player (Nov 29). On joining
     * again the ship may be somewhere else: a coasting ship is moved along its orbit when it loads
     * (55 blocks on Nov 29, then it crossed a cube edge and flew off), while the player comes back
     * at their saved spot, not seated. They are sat down on that seat as soon as the ship is loaded,
     * wherever it is.
     */
    private static final String TAG = "spacemod_rejoin_seat";

    private record Back(ServerLevel level, UUID ship, BlockPos seat, long deadline) {}

    private static final Map<UUID, Back> BACK = new HashMap<>();

    @SubscribeEvent
    public static void onLogout(net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer p) || !(p.level() instanceof ServerLevel level)) return;
        BACK.remove(p.getUUID());
        p.getPersistentData().remove(TAG);
        Entity seat = p.getVehicle();
        if (seat == null) return;
        var sub = Sable.HELPER.getContaining(level, seat.getX(), seat.getZ());
        if (!(sub instanceof dev.ryanhcode.sable.sublevel.ServerSubLevel ship)) return;
        BlockPos pos = BlockPos.containing(seat.getX(), seat.getY(), seat.getZ());
        net.minecraft.nbt.CompoundTag t = new net.minecraft.nbt.CompoundTag();
        t.putUUID("ship", ship.getUniqueId());
        t.putString("dim", level.dimension().location().toString());
        t.putLong("seat", pos.asLong());
        p.getPersistentData().put(TAG, t); // saved with the player right after this event
        SpaceMod.LOGGER.info("[rejoin seat] {} quit seated on ship {} (seat {}): will be sat back down there",
                p.getGameProfile().getName(), ship.getUniqueId().toString().substring(0, 8), pos.toShortString());
    }

    @SubscribeEvent
    public static void onLogin(net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer p)) return;
        STRANDED_CHECK.put(p.getUUID(), p.level().getGameTime() + 60);
        net.minecraft.nbt.CompoundTag t = p.getPersistentData().getCompound(TAG);
        p.getPersistentData().remove(TAG);
        if (!t.hasUUID("ship") || !(p.level() instanceof ServerLevel level)
                || !level.dimension().location().toString().equals(t.getString("dim"))) return;
        BACK.put(p.getUUID(), new Back(level, t.getUUID("ship"), BlockPos.of(t.getLong("seat")), level.getGameTime() + WAIT_TICKS));
    }

    private static void backOnSeats(net.minecraft.server.MinecraftServer server) {
        Iterator<Map.Entry<UUID, Back>> it = BACK.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Back> e = it.next();
            Back b = e.getValue();
            ServerPlayer player = server.getPlayerList().getPlayer(e.getKey());
            if (player == null || player.level() != b.level) { it.remove(); continue; }
            if (PENDING.containsKey(e.getKey())) continue; // the other path (ship not loaded at all) has it
            String name = player.getGameProfile().getName();
            if (player.getVehicle() != null) {
                SpaceMod.LOGGER.info("[rejoin seat] {}: back on a seat by itself", name);
                it.remove();
                continue;
            }
            dev.ryanhcode.sable.sublevel.ServerSubLevel ship = null;
            for (var sub : dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(b.level).getAllSubLevels()) {
                if (sub instanceof dev.ryanhcode.sable.sublevel.ServerSubLevel s && s.getUniqueId().equals(b.ship) && !s.isRemoved()) { ship = s; break; }
            }
            if (ship == null) {
                if (b.level.getGameTime() > b.deadline) {
                    SpaceMod.LOGGER.warn("[rejoin seat] {}: ship {} never loaded near you in {} s; left where you are",
                            name, b.ship.toString().substring(0, 8), WAIT_TICKS / 20);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Your ship didn't load: find it with /spacemod ship list"), false);
                    it.remove();
                }
                continue;
            }
            it.remove();
            BlockPos seatBlock = null;
            for (BlockPos pos : new BlockPos[]{b.seat, b.seat.below()}) {
                String block = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b.level.getBlockState(pos).getBlock()).getPath();
                if (block.contains("seat")) { seatBlock = pos; break; }
            }
            if (seatBlock == null) {
                SpaceMod.LOGGER.warn("[rejoin seat] {}: ship {} is here but its seat at {} is gone", name, b.ship.toString().substring(0, 8), b.seat.toShortString());
                continue;
            }
            net.minecraft.world.phys.Vec3 before = player.position();
            net.minecraft.world.phys.Vec3 w = ship.logicalPose().transformPosition(net.minecraft.world.phys.Vec3.atBottomCenterOf(seatBlock).add(0, 0.5, 0));
            player.teleportTo(b.level, w.x, w.y, w.z, java.util.Set.of(), player.getYRot(), player.getXRot());
            Entity v = ShipTransfer.remakeSeat(b.level, seatBlock, player);
            SpaceMod.LOGGER.info("[rejoin seat] {}: sat back down on ship {} (seat {}), {} blocks from where you joined ({})",
                    name, b.ship.toString().substring(0, 8), seatBlock.toShortString(), Math.round(before.distanceTo(w)), v != null ? "ok" : "failed");
        }
    }

    /**
     * Someone left standing in plot space with no ship there (an earlier rejoin that went wrong,
     * before this fix): put them on the planet's spawn rather than in the void.
     */
    private static void checkStranded(net.minecraft.server.MinecraftServer server) {
        Iterator<Map.Entry<UUID, Long>> it = STRANDED_CHECK.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Long> e = it.next();
            ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
            if (p == null) {
                it.remove();
                continue;
            }
            if (!(p.level() instanceof ServerLevel level) || level.getGameTime() < e.getValue()) continue;
            it.remove();
            if (PENDING.containsKey(p.getUUID()) || p.getVehicle() != null) continue;
            if (Math.abs(p.getX()) < PLOT_SPACE && Math.abs(p.getZ()) < PLOT_SPACE) continue;
            if (Sable.HELPER.getContaining(level, p.getX(), p.getZ()) != null) continue;
            BlockPos spawn = level.getSharedSpawnPos();
            level.getChunkSource().addRegionTicket(TICKET, new ChunkPos(spawn), 1, new ChunkPos(spawn), true);
            level.getChunk(spawn.getX() >> 4, spawn.getZ() >> 4);
            int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, spawn.getX(), spawn.getZ()) + 1;
            p.teleportTo(level, spawn.getX() + 0.5, y, spawn.getZ() + 0.5, p.getYRot(), p.getXRot());
            p.displayClientMessage(net.minecraft.network.chat.Component.literal("You were stranded outside the world (ship not loaded) and were moved to spawn"), false);
            SpaceMod.LOGGER.warn("[rejoin seat] {} joined standing in ship plot space at {} {} {} with no ship there: moved to spawn {}",
                    p.getGameProfile().getName(), Math.round(p.getX()), Math.round(p.getY()), Math.round(p.getZ()), spawn.toShortString());
        }
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!STRANDED_CHECK.isEmpty()) checkStranded(event.getServer());
        if (!BACK.isEmpty()) backOnSeats(event.getServer());
        if (PENDING.isEmpty()) return;
        Iterator<Map.Entry<UUID, Pending>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Pending> e = it.next();
            Pending p = e.getValue();
            ServerPlayer player = event.getServer().getPlayerList().getPlayer(e.getKey());
            if (player == null || player.level() != p.level) {
                it.remove();
                continue;
            }
            p.level.getChunkSource().addRegionTicket(TICKET, p.chunk, 3, p.chunk, true); // keep it until done
            boolean shipHere = Sable.HELPER.getContaining(p.level, p.seat.getX() + 0.5, p.seat.getZ() + 0.5) != null;
            if (shipHere && player.getVehicle() != null) {
                SpaceMod.LOGGER.info("[rejoin seat] {}: ship loaded, still seated", player.getGameProfile().getName());
                it.remove();
                continue;
            }
            if (shipHere) {
                for (BlockPos pos : new BlockPos[]{p.seat, p.seat.below()}) {
                    String block = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(p.level.getBlockState(pos).getBlock()).getPath();
                    if (!block.contains("seat")) continue;
                    Entity v = ShipTransfer.remakeSeat(p.level, pos, player);
                    SpaceMod.LOGGER.info("[rejoin seat] {}: ship loaded, sat back down on the seat at {} ({})",
                            player.getGameProfile().getName(), pos.toShortString(), v != null ? "ok" : "failed");
                    break;
                }
                it.remove();
                continue;
            }
            if (p.level.getGameTime() > p.deadline) {
                if (player.getVehicle() != null) player.stopRiding();
                player.teleportTo(p.level, p.wx, p.wy, p.wz, player.getYRot(), player.getXRot());
                SpaceMod.LOGGER.warn("[rejoin seat] {}: the ship never loaded; put back at {} {} {}",
                        player.getGameProfile().getName(), Math.round(p.wx), Math.round(p.wy), Math.round(p.wz));
                it.remove();
            }
        }
    }
}
