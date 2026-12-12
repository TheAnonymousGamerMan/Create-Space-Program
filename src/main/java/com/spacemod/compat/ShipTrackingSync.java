package com.spacemod.compat;

import com.spacemod.SpaceMod;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Sable creates a client's ship over TCP, but its first movement can overtake creation over UDP.
 * Send a marker after the tracking bundles. Until it comes back, use Sable's ordered TCP path.
 * All accesses are on the server thread. A reconnect gets a new player and a fresh sequence.
 */
public final class ShipTrackingSync {
    private ShipTrackingSync() {}

    private static final class State {
        long pending;
        boolean confirmed;
    }

    private static final Map<ServerPlayer, State> clients = new WeakHashMap<>();
    private static long sequence;

    private record Marker(long id) implements CustomPacketPayload {
        static final Type<Marker> TYPE = new Type<>(SpaceMod.id("ship_tracking_sync"));
        static final StreamCodec<FriendlyByteBuf, Marker> CODEC = StreamCodec.of(
                (buf, m) -> buf.writeLong(m.id), buf -> new Marker(buf.readLong()));

        @Override
        public Type<Marker> type() { return TYPE; }
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playBidirectional(Marker.TYPE, Marker.CODEC, (marker, context) -> {
            if (context.flow().isClientbound()) {
                context.reply(marker);
            } else if (context.player() instanceof ServerPlayer player) {
                // An older reply cannot release a more recent tracking batch.
                State state = clients.get(player);
                if (state != null && state.pending != 0 && state.pending == marker.id) {
                    state.pending = 0;
                    if (!state.confirmed) {
                        state.confirmed = true;
                        SpaceMod.LOGGER.info("[tracking] {} acknowledged initial ship sync", player.getScoreboardName());
                    }
                }
            }
        });
    }

    public static void sent(ServerPlayer player) {
        long id = ++sequence;
        clients.computeIfAbsent(player, ignored -> new State()).pending = id;
        // Older clients stay on Sable's TCP path for this session.
        if (player.connection.hasChannel(Marker.TYPE))
            PacketDistributor.sendToPlayer(player, new Marker(id));
    }

    public static boolean waiting(ServerPlayer player) {
        State state = clients.get(player);
        return state != null && state.pending != 0;
    }
}
