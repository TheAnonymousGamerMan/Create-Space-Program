package com.spacemod.space;

import com.spacemod.SpaceMod;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.SolarSystem;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.joml.Vector3dc;

/**
 * The bubble a player in the space dimension is in: its slot and anchor state (canonical,
 * heliocentric, with its reference body). With it the client knows where its camera really is in
 * the solar system and draws the planet, Sun and stars exactly as the planet dimension does
 * (client/space/OrbitView), so a hand-off between the two shows the same view.
 */
public record BubbleView(int bubble, double sx, double sy, double sz, double t,
                         double rx, double ry, double rz, double vx, double vy, double vz, String ref,
                         double px, double py, double pz, double clock, double warp) implements CustomPacketPayload {
    public static final Type<BubbleView> TYPE = new Type<>(SpaceMod.id("bubble_view"));
    public static final StreamCodec<ByteBuf, BubbleView> CODEC = new StreamCodec<>() {
        @Override
        public BubbleView decode(ByteBuf b) {
            return new BubbleView(b.readInt(), b.readDouble(), b.readDouble(), b.readDouble(), b.readDouble(),
                    b.readDouble(), b.readDouble(), b.readDouble(), b.readDouble(), b.readDouble(), b.readDouble(),
                    ByteBufCodecs.STRING_UTF8.decode(b), b.readDouble(), b.readDouble(), b.readDouble(), b.readDouble(), b.readDouble());
        }

        @Override
        public void encode(ByteBuf b, BubbleView v) {
            b.writeInt(v.bubble);
            b.writeDouble(v.sx); b.writeDouble(v.sy); b.writeDouble(v.sz); b.writeDouble(v.t);
            b.writeDouble(v.rx); b.writeDouble(v.ry); b.writeDouble(v.rz);
            b.writeDouble(v.vx); b.writeDouble(v.vy); b.writeDouble(v.vz);
            ByteBufCodecs.STRING_UTF8.encode(b, v.ref);
            b.writeDouble(v.px); b.writeDouble(v.py); b.writeDouble(v.pz);
            b.writeDouble(v.clock); b.writeDouble(v.warp);
        }
    };

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public static java.util.function.Consumer<BubbleView> clientReceiver = v -> {};

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("2").optional().playToClient(TYPE, CODEC, (p, ctx) -> ctx.enqueueWork(() -> clientReceiver.accept(p)));
    }

    /** Sends each player in space the bubble they (or the ship they sit in) are in. */
    static void sendAll(ServerLevel space, BubbleData data) {
        for (ServerPlayer p : space.players()) send(space, data, p);
    }

    static void send(ServerLevel space, BubbleData data, ServerPlayer p) {
        D3 at;
        var ship = Flight.shipOf(p);
        if (p.getVehicle() != null && ship != null) {
            Vector3dc s = ship.logicalPose().position();
            at = new D3(s.x(), s.y(), s.z());
        } else {
            at = new D3(p.getX(), p.getY(), p.getZ());
        }
        BubbleData.Bubble b = SpaceBubbles.bubbleAt(data, at);
        if (b == null) return;
        SolarSystem.State a = b.frame.anchorAt(b.time(Flight.time(space, 0)));
        D3 slot = b.frame.slot;
        PacketDistributor.sendToPlayer(p, new BubbleView(b.id, slot.x(), slot.y(), slot.z(), a.t(),
                a.r().x(), a.r().y(), a.r().z(), a.v().x(), a.v().y(), a.v().z(), a.ref().name,
                at.x(), at.y(), at.z(), b.clock, b.warp)); // where the server has you (your ship's centre if seated); the bubble's clock and warp
    }
}
