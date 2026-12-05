package com.spacemod.planet.globe;

import com.spacemod.SpaceMod;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Packets for the distant planet: the client asks for the planet survey up to a resolution, the
 * server answers face by face, coarse levels first.
 */
public final class GlobeNet {
    private GlobeNet() {}

    /** Client -> server: send me this dimension's survey, levels up to maxRes texels per face side. */
    public record Request(String dimension, int maxRes) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(SpaceMod.id("globe_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.dimension);
                    buf.writeVarInt(p.maxRes);
                },
                buf -> new Request(buf.readUtf(), buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Server -> client: one face at one resolution. heights[j * res + i] = world-generator land
     * height (first free block above the ground, water ignored) at texel (i, j); biomes are
     * indices into palette (biome ids). Texel (i, j) is face home position
     * (x0 + (i + 0.5) * S / res, z0 + (j + 0.5) * S / res).
     */
    public record FaceData(String dimension, int circumference, int res, int face, int seaLevel,
                           List<String> palette, short[] heights, short[] biomes) implements CustomPacketPayload {
        public static final Type<FaceData> TYPE = new Type<>(SpaceMod.id("globe_face"));
        public static final StreamCodec<FriendlyByteBuf, FaceData> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.dimension);
                    buf.writeVarInt(p.circumference);
                    buf.writeVarInt(p.res);
                    buf.writeByte(p.face);
                    buf.writeVarInt(p.seaLevel);
                    buf.writeVarInt(p.palette.size());
                    for (String s : p.palette) buf.writeUtf(s);
                    for (short h : p.heights) buf.writeShort(h);
                    for (short b : p.biomes) buf.writeShort(b);
                },
                buf -> {
                    String dim = buf.readUtf();
                    int c = buf.readVarInt(), res = buf.readVarInt(), face = buf.readByte(), sea = buf.readVarInt();
                    int n = buf.readVarInt();
                    List<String> pal = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) pal.add(buf.readUtf());
                    short[] h = new short[res * res], b = new short[res * res];
                    for (int i = 0; i < h.length; i++) h[i] = buf.readShort();
                    for (int i = 0; i < b.length; i++) b[i] = buf.readShort();
                    return new FaceData(dim, c, res, face, sea, pal, h, b);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client-side receiver (set by the client mod; the server never calls it). */
    public static Consumer<FaceData> clientReceiver = d -> {};

    public static void register(RegisterPayloadHandlersEvent event) {
        var r = event.registrar("1").optional();
        r.playToServer(Request.TYPE, Request.CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) context.enqueueWork(() -> GlobeSurvey.request(player, payload));
        });
        r.playToClient(FaceData.TYPE, FaceData.CODEC, (payload, context) -> context.enqueueWork(() -> clientReceiver.accept(payload)));
    }
}
