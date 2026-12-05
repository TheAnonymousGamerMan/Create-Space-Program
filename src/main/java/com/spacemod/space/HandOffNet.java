package com.spacemod.space;

import com.spacemod.SpaceMod;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * The hand-off handshake, per transfer id:
 *  1. Prepare (server -> riders), a few seconds before the crossing: the destination dimension.
 *     The client starts keeping its last frame and answers Armed.
 *  2. Commit (server -> riders), just before the ship moves: the turn applied to the ship (so the
 *     camera direction can follow it). The dimension change comes right after on the same
 *     connection.
 *  3. Shown (client -> server): the new view was revealed (or the fallback was used), and how long
 *     it took, for the log.
 */
public final class HandOffNet {
    private HandOffNet() {}

    public record Prepare(int id, ResourceLocation destination) implements CustomPacketPayload {
        public static final Type<Prepare> TYPE = new Type<>(SpaceMod.id("handoff_prepare"));
        public static final StreamCodec<ByteBuf, Prepare> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Prepare::id, ResourceLocation.STREAM_CODEC, Prepare::destination, Prepare::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record Armed(int id) implements CustomPacketPayload {
        public static final Type<Armed> TYPE = new Type<>(SpaceMod.id("handoff_armed"));
        public static final StreamCodec<ByteBuf, Armed> CODEC = ByteBufCodecs.VAR_INT.map(Armed::new, Armed::id);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record Commit(int id, ResourceLocation destination, float qx, float qy, float qz, float qw) implements CustomPacketPayload {
        public static final Type<Commit> TYPE = new Type<>(SpaceMod.id("handoff_commit"));
        public static final StreamCodec<ByteBuf, Commit> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Commit::id, ResourceLocation.STREAM_CODEC, Commit::destination,
                ByteBufCodecs.FLOAT, Commit::qx, ByteBufCodecs.FLOAT, Commit::qy, ByteBufCodecs.FLOAT, Commit::qz,
                ByteBufCodecs.FLOAT, Commit::qw, Commit::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record Shown(int id, int millis, String how) implements CustomPacketPayload {
        public static final Type<Shown> TYPE = new Type<>(SpaceMod.id("handoff_shown"));
        public static final StreamCodec<ByteBuf, Shown> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Shown::id, ByteBufCodecs.VAR_INT, Shown::millis, ByteBufCodecs.STRING_UTF8, Shown::how, Shown::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /**
     * Client -> server, once a second in space: the largest distance (m) in the last second between
     * where this game has you (your ship's centre if seated) and where the server says, so tests and
     * the log can see the client's copy drifting (Nov 29: 2,100 m for 45 s after a hand-off).
     */
    public record ViewReport(float maxOffset) implements CustomPacketPayload {
        public static final Type<ViewReport> TYPE = new Type<>(SpaceMod.id("space_view_report"));
        public static final StreamCodec<ByteBuf, ViewReport> CODEC = ByteBufCodecs.FLOAT.map(ViewReport::new, ViewReport::maxOffset);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public static java.util.function.Consumer<Prepare> clientPrepare = p -> {};
    public static java.util.function.Consumer<Commit> clientCommit = p -> {};

    public static void register(RegisterPayloadHandlersEvent event) {
        var r = event.registrar("1").optional();
        r.playToClient(Prepare.TYPE, Prepare.CODEC, (p, ctx) -> ctx.enqueueWork(() -> clientPrepare.accept(p)));
        r.playToClient(Commit.TYPE, Commit.CODEC, (p, ctx) -> ctx.enqueueWork(() -> clientCommit.accept(p)));
        r.playToServer(Armed.TYPE, Armed.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ctx.enqueueWork(() -> HandOff.armed(sp, p.id()));
        });
        r.playToServer(Shown.TYPE, Shown.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ctx.enqueueWork(() -> HandOff.shown(sp, p));
        });
        r.playToServer(ViewReport.TYPE, ViewReport.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ctx.enqueueWork(() -> HandOffTest.onViewReport(sp, p.maxOffset()));
        });
    }
}
