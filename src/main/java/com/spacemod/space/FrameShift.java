package com.spacemod.space;

import com.spacemod.SpaceMod;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Tells clients that some ships and entities in a dimension were just moved by dp in Minecraft
 * coordinates without moving in reality (a bubble re-centring, merging or splitting). The client
 * shifts what it already has (Sable's buffered ship poses, entity positions) by the same amount
 * at once, so nothing sweeps across the screen while its interpolation catches up and the
 * camera doesn't jump relative to its surroundings. Sent before the server moves them.
 *
 * Which buffered poses are "before the move" is decided by position (the move is hundreds of
 * metres or more, a ship moves a few metres per tick), not by tick number, so it is robust to
 * Sable's snapshots arriving late over UDP.
 */
/*
 * dv (m/s) and pushed: the players among them whose own velocity changes by dv. Players move on
 * their own client, so the server's copy of their velocity is 0: it used to send dv as their new
 * absolute velocity (a motion packet), which turned every re-centre into "your velocity := minus
 * what it was" (Nov 29: -35 m/s became +33 m/s while slowing down, and the bubble ping-ponged).
 * The client now adds dv to its own velocity.
 */
public record FrameShift(ResourceLocation dimension, double dx, double dy, double dz, List<Ship> ships, List<Integer> entities,
                         double dvx, double dvy, double dvz, List<Integer> pushed)
        implements CustomPacketPayload {
    public record Ship(UUID id, double x, double y, double z) {}

    public static final Type<FrameShift> TYPE = new Type<>(SpaceMod.id("frame_shift"));
    public static final StreamCodec<FriendlyByteBuf, FrameShift> CODEC = StreamCodec.of(FrameShift::write, FrameShift::read);

    public static Consumer<FrameShift> clientReceiver = s -> {};

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void write(FriendlyByteBuf b, FrameShift s) {
        b.writeResourceLocation(s.dimension);
        b.writeDouble(s.dx); b.writeDouble(s.dy); b.writeDouble(s.dz);
        b.writeVarInt(s.ships.size());
        for (Ship x : s.ships) { b.writeUUID(x.id); b.writeDouble(x.x); b.writeDouble(x.y); b.writeDouble(x.z); }
        b.writeVarInt(s.entities.size());
        for (int id : s.entities) b.writeVarInt(id);
        b.writeDouble(s.dvx); b.writeDouble(s.dvy); b.writeDouble(s.dvz);
        b.writeVarInt(s.pushed.size());
        for (int id : s.pushed) b.writeVarInt(id);
    }

    private static FrameShift read(FriendlyByteBuf b) {
        ResourceLocation dim = b.readResourceLocation();
        double dx = b.readDouble(), dy = b.readDouble(), dz = b.readDouble();
        int n = b.readVarInt();
        List<Ship> ships = new ArrayList<>(n);
        for (int i = 0; i < n; i++) ships.add(new Ship(b.readUUID(), b.readDouble(), b.readDouble(), b.readDouble()));
        int m = b.readVarInt();
        List<Integer> ents = new ArrayList<>(m);
        for (int i = 0; i < m; i++) ents.add(b.readVarInt());
        double vx = b.readDouble(), vy = b.readDouble(), vz = b.readDouble();
        int k = b.readVarInt();
        List<Integer> pushed = new ArrayList<>(k);
        for (int i = 0; i < k; i++) pushed.add(b.readVarInt());
        return new FrameShift(dim, dx, dy, dz, ships, ents, vx, vy, vz, pushed);
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToClient(TYPE, CODEC, (p, ctx) -> ctx.enqueueWork(() -> clientReceiver.accept(p)));
    }
}
