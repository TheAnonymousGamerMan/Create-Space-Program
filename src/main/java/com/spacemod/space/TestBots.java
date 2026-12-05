package com.spacemod.space;

import com.mojang.authlib.GameProfile;
import com.spacemod.SpaceMod;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Simulated players for multiplayer tests in a single-player world (no second game needed).
 *
 * A bot is a real ServerPlayer in the player list and in a level, so everything server-side that
 * goes by players (hand-off riders, seats, chunk loading, bubbles) treats it like anyone else. It
 * has no network connection: everything sent to it is dropped, except that it answers the
 * hand-off handshake like a game would (Armed on Prepare, Shown a few ticks after Commit), unless
 * made "silent", which tests the server's wait for a client that never answers. It acknowledges
 * chunk batches every tick like a quick client. Bots are not saved with the world: they leave when
 * removed or when the server stops. Real players see them (player info is sent).
 */
public final class TestBots {
    private TestBots() {}

    private static final Map<UUID, ServerPlayer> BOTS = new LinkedHashMap<>();
    private static final Map<UUID, io.netty.channel.embedded.EmbeddedChannel> CHANNELS = new java.util.HashMap<>();
    private static final List<Runnable> LATER = new ArrayList<>();
    private static final List<long[]> LATER_AT = new ArrayList<>();
    private static Field unacked;

    public static List<ServerPlayer> all() { return new ArrayList<>(BOTS.values()); }

    public static boolean isBot(ServerPlayer p) { return BOTS.containsKey(p.getUUID()); }

    /** A new bot at the given position; null (and the reason logged) if it couldn't be made. */
    @Nullable
    public static ServerPlayer spawn(ServerLevel level, String name, Vec3 at, boolean silent) {
        MinecraftServer server = level.getServer();
        GameProfile profile = new GameProfile(UUIDUtil.createOfflinePlayerUUID(name), name);
        if (server.getPlayerList().getPlayer(profile.getId()) != null) {
            SpaceMod.LOGGER.info("[test bots] {} is already here", name);
            return null;
        }
        try {
            ServerPlayer bot = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
            // NeoForge reads each connection's negotiated payloads from its netty channel (Nov 28:
            // a bot with no channel crashed the server in MinecraftServer.synchronizeTime ->
            // NetworkRegistry.hasChannel). An in-memory channel, with the negotiation copied from a
            // real player's connection, so the bot "has" the same channels as a real game.
            Connection connection = new Connection(PacketFlow.SERVERBOUND);
            io.netty.channel.embedded.EmbeddedChannel channel = new io.netty.channel.embedded.EmbeddedChannel(connection);
            copyNegotiation(server, channel);
            CHANNELS.put(profile.getId(), channel);
            new Listener(server, connection, bot, CommonListenerCookie.createInitial(profile, false), silent);
            bot.moveTo(at.x, at.y, at.z, 0, 0);
            add(server.getPlayerList(), bot);
            BOTS.put(bot.getUUID(), bot);
            server.getPlayerList().broadcastAll(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(bot)));
            level.addNewPlayer(bot);
            bot.setGameMode(GameType.CREATIVE); // no fall damage, no hunger
            SpaceMod.LOGGER.info("[test bots] {} joined in {} at {}{}", name, level.dimension().location(), ShipTransfer.fmt(at), silent ? " (silent: never answers the hand-off)" : "");
            return bot;
        } catch (ReflectiveOperationException | RuntimeException e) {
            SpaceMod.LOGGER.warn("[test bots] could not make {}", name, e);
            return null;
        }
    }

    /** Copy NeoForge's channel attributes (negotiated payloads, connection type...) from a real player's connection. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void copyNegotiation(MinecraftServer server, io.netty.channel.Channel to) {
        ServerPlayer real = null;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) if (!isBot(p)) { real = p; break; }
        if (real == null) { SpaceMod.LOGGER.warn("[test bots] no real player to copy the network setup from"); return; }
        io.netty.channel.Channel from = real.connection.getConnection().channel();
        if (from == null) return;
        int n = 0;
        for (Field f : net.neoforged.neoforge.network.registration.ChannelAttributes.class.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()) || !io.netty.util.AttributeKey.class.isAssignableFrom(f.getType())) continue;
            try {
                f.setAccessible(true);
                io.netty.util.AttributeKey key = (io.netty.util.AttributeKey) f.get(null);
                Object v = from.attr(key).get();
                if (v != null) { to.attr(key).set(v); n++; }
            } catch (ReflectiveOperationException | RuntimeException e) {
                SpaceMod.LOGGER.warn("[test bots] couldn't copy {}", f.getName(), e);
            }
        }
        SpaceMod.LOGGER.info("[test bots] network setup copied from {} ({} setting(s))", real.getScoreboardName(), n);
    }

    @SuppressWarnings("unchecked")
    private static void add(PlayerList list, ServerPlayer bot) throws ReflectiveOperationException {
        Field players = PlayerList.class.getDeclaredField("players");
        players.setAccessible(true);
        ((List<ServerPlayer>) players.get(list)).add(bot);
        Field byId = PlayerList.class.getDeclaredField("playersByUUID");
        byId.setAccessible(true);
        ((Map<UUID, ServerPlayer>) byId.get(list)).put(bot.getUUID(), bot);
    }

    public static void remove(ServerPlayer bot) {
        BOTS.remove(bot.getUUID());
        // not closed: closing would disconnect the bot a second time through the vanilla path
        io.netty.channel.embedded.EmbeddedChannel ch = CHANNELS.remove(bot.getUUID());
        if (ch != null) ch.releaseOutbound();
        try {
            if (bot.getVehicle() != null) bot.stopRiding(); // or the player list takes the seat away with it
            bot.getServer().getPlayerList().remove(bot);
            SpaceMod.LOGGER.info("[test bots] {} left", bot.getScoreboardName());
        } catch (RuntimeException e) {
            SpaceMod.LOGGER.warn("[test bots] removing {} failed", bot.getScoreboardName(), e);
        }
    }

    public static int removeAll() {
        int n = BOTS.size();
        for (ServerPlayer b : all()) remove(b);
        return n;
    }

    private static void later(long tick, Runnable r) {
        LATER.add(r);
        LATER_AT.add(new long[]{tick});
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (BOTS.isEmpty() && LATER.isEmpty()) return;
        long now = event.getServer().getTickCount();
        for (int i = 0; i < LATER.size(); ) {
            if (LATER_AT.get(i)[0] <= now) {
                Runnable r = LATER.remove(i);
                LATER_AT.remove(i);
                try { r.run(); } catch (RuntimeException e) { SpaceMod.LOGGER.warn("[test bots] answer failed", e); }
            } else i++;
        }
        for (ServerPlayer bot : all()) {
            if (bot.isRemoved() && bot.getServer().getPlayerList().getPlayer(bot.getUUID()) == null) { BOTS.remove(bot.getUUID()); continue; }
            try {
                io.netty.channel.embedded.EmbeddedChannel ch = CHANNELS.get(bot.getUUID());
                if (ch != null) { ch.runPendingTasks(); ch.releaseOutbound(); } // anything written past the listener
                bot.serverLevel().getChunkSource().move(bot);
                // acknowledge chunk batches like a quick client
                Object sender = bot.connection.chunkSender;
                if (unacked == null) {
                    unacked = sender.getClass().getDeclaredField("unacknowledgedBatches");
                    unacked.setAccessible(true);
                }
                if (unacked.getInt(sender) > 0) bot.connection.chunkSender.onChunkBatchReceivedByClient(64.0F);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // not essential for the tests
            }
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        removeAll();
        LATER.clear();
        LATER_AT.clear();
    }

    /** The bot's side of the connection: drops everything, answers the hand-off handshake. */
    private static final class Listener extends ServerGamePacketListenerImpl {
        private final boolean silent;

        Listener(MinecraftServer server, Connection connection, ServerPlayer player, CommonListenerCookie cookie, boolean silent) {
            super(server, connection, player, cookie);
            this.silent = silent;
        }

        @Override
        public void send(Packet<?> packet, @Nullable PacketSendListener listener) {
            if (silent || !(packet instanceof ClientboundCustomPayloadPacket cp)) return;
            long now = player.getServer().getTickCount();
            ServerPlayer me = player;
            if (cp.payload() instanceof HandOffNet.Prepare pr) {
                later(now + 1, () -> HandOff.armed(me, pr.id()));
            } else if (cp.payload() instanceof HandOffNet.Commit cm) {
                later(now + 4, () -> HandOff.shown(me, new HandOffNet.Shown(cm.id(), 200, "test bot")));
            }
        }
    }
}
