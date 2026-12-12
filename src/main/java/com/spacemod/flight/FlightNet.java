package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.content.FlightComputerMenu;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.PlanetFrame;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Flight packets: pilot input (client -> server) and telemetry (server -> client). */
public final class FlightNet {
    private FlightNet() {}

    /** Throttle commands. */
    public static final byte HOLD = 0, UP = 1, DOWN = 2, CUT = 3, FULL = 4;

    /** Sent every client tick while piloting. pitch/yaw/roll in [-1, 1]. */
    public record Input(float pitch, float yaw, float roll, byte throttle) implements CustomPacketPayload {
        public static final Type<Input> TYPE = new Type<>(SpaceMod.id("flight_input"));
        public static final StreamCodec<FriendlyByteBuf, Input> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeFloat(p.pitch);
                    buf.writeFloat(p.yaw);
                    buf.writeFloat(p.roll);
                    buf.writeByte(p.throttle);
                },
                buf -> new Input(buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readByte()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * The ship's orbit as the server has it: inertial state at time t, plus the planet's
     * constants, so the client can compute apsides, countdowns and the predicted path itself.
     */
    public record Telemetry(double t, double rx, double ry, double rz, double vx, double vy, double vz,
                            double mu, double radius, double datumY, double omega, double atmosphereTop,
                            double surfaceSpeed, float throttle, byte mode, boolean pilot, int circumference,
                            byte hold, int engines, double mass, double maxAccel,
                            boolean nodeActive, double nodeTime, double nodePro, double nodeNrm, double nodeRad,
                            double remX, double remY, double remZ,
                            float holdError, double headX, double headY, double headZ,
                            double topX, double topY, double topZ, byte auto,
                            double fuel, double fuelCapacity, double deltaV, String shipName)
            implements CustomPacketPayload {
        public static final Type<Telemetry> TYPE = new Type<>(SpaceMod.id("flight_telemetry"));
        public static final StreamCodec<FriendlyByteBuf, Telemetry> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeDouble(p.t);
                    buf.writeDouble(p.rx);
                    buf.writeDouble(p.ry);
                    buf.writeDouble(p.rz);
                    buf.writeDouble(p.vx);
                    buf.writeDouble(p.vy);
                    buf.writeDouble(p.vz);
                    buf.writeDouble(p.mu);
                    buf.writeDouble(p.radius);
                    buf.writeDouble(p.datumY);
                    buf.writeDouble(p.omega);
                    buf.writeDouble(p.atmosphereTop);
                    buf.writeDouble(p.surfaceSpeed);
                    buf.writeFloat(p.throttle);
                    buf.writeByte(p.mode);
                    buf.writeBoolean(p.pilot);
                    buf.writeVarInt(p.circumference);
                    buf.writeByte(p.hold);
                    buf.writeVarInt(p.engines);
                    buf.writeDouble(p.mass);
                    buf.writeDouble(p.maxAccel);
                    buf.writeBoolean(p.nodeActive);
                    buf.writeDouble(p.nodeTime);
                    buf.writeDouble(p.nodePro);
                    buf.writeDouble(p.nodeNrm);
                    buf.writeDouble(p.nodeRad);
                    buf.writeDouble(p.remX);
                    buf.writeDouble(p.remY);
                    buf.writeDouble(p.remZ);
                    buf.writeFloat(p.holdError);
                    buf.writeDouble(p.headX);
                    buf.writeDouble(p.headY);
                    buf.writeDouble(p.headZ);
                    buf.writeDouble(p.topX);
                    buf.writeDouble(p.topY);
                    buf.writeDouble(p.topZ);
                    buf.writeByte(p.auto);
                    buf.writeDouble(p.fuel);
                    buf.writeDouble(p.fuelCapacity);
                    buf.writeDouble(p.deltaV);
                    buf.writeUtf(p.shipName, FlightComputerMenu.MAX_NAME);
                },
                buf -> new Telemetry(buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                        buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                        buf.readDouble(), buf.readDouble(), buf.readFloat(), buf.readByte(), buf.readBoolean(), buf.readVarInt(),
                        buf.readByte(), buf.readVarInt(), buf.readDouble(), buf.readDouble(),
                        buf.readBoolean(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                        buf.readDouble(), buf.readDouble(), buf.readDouble(),
                        buf.readFloat(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                        buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readByte(),
                        buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readUtf(FlightComputerMenu.MAX_NAME)));

        public D3 r() {
            return new D3(rx, ry, rz);
        }

        public D3 v() {
            return new D3(vx, vy, vz);
        }

        /** The ship's thrust axis (inertial unit vector), or null. */
        public D3 heading() {
            return Double.isFinite(headX) && (headX != 0 || headY != 0 || headZ != 0) ? new D3(headX, headY, headZ) : null;
        }

        /** The ship's up (inertial unit vector), or null. */
        public D3 top() {
            return Double.isFinite(topX) && (topX != 0 || topY != 0 || topZ != 0) ? new D3(topX, topY, topZ) : null;
        }

        /** Rocket Fuel is needed (Dec 11): false when the engines fire without it (fuel is sent as -1). */
        public boolean fuelNeeded() {
            return fuel >= 0;
        }

        /** Delta-v still to do for the node (inertial), as the server counts it. */
        public D3 remaining() {
            return new D3(remX, remY, remZ);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Attitude hold mode (Craft.Hold ordinal), from the pilot. */
    /** Auto burn on or off (Dec 5). */
    public record AutoBurn(boolean on) implements CustomPacketPayload {
        public static final Type<AutoBurn> TYPE = new Type<>(SpaceMod.id("flight_auto_burn"));
        public static final StreamCodec<FriendlyByteBuf, AutoBurn> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeBoolean(p.on), buf -> new AutoBurn(buf.readBoolean()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record HoldSet(byte mode) implements CustomPacketPayload {
        public static final Type<HoldSet> TYPE = new Type<>(SpaceMod.id("flight_hold"));
        public static final StreamCodec<FriendlyByteBuf, HoldSet> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeByte(p.mode), buf -> new HoldSet(buf.readByte()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Set (active) or delete the ship's maneuver node: absolute orbital time and delta-v components. */
    public record NodeSet(boolean active, double time, double pro, double nrm, double rad) implements CustomPacketPayload {
        public static final Type<NodeSet> TYPE = new Type<>(SpaceMod.id("flight_node"));
        public static final StreamCodec<FriendlyByteBuf, NodeSet> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBoolean(p.active);
                    buf.writeDouble(p.time);
                    buf.writeDouble(p.pro);
                    buf.writeDouble(p.nrm);
                    buf.writeDouble(p.rad);
                },
                buf -> new NodeSet(buf.readBoolean(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client-side receiver (set by the client mod; the server never calls it). */
    public static java.util.function.Consumer<Telemetry> clientReceiver = t -> {};

    public static void register(RegisterPayloadHandlersEvent event) {
        var r = event.registrar("5").optional(); // named ship telemetry
        r.playToServer(FlightComputerMenu.Save.TYPE, FlightComputerMenu.Save.CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) context.enqueueWork(() -> payload.apply(player));
        });
        r.playToServer(Input.TYPE, Input.CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) context.enqueueWork(() -> input(player, payload));
        });
        r.playToServer(HoldSet.TYPE, HoldSet.CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) context.enqueueWork(() -> hold(player, payload));
        });
        r.playToServer(NodeSet.TYPE, NodeSet.CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) context.enqueueWork(() -> node(player, payload));
        });
        r.playToServer(AutoBurn.TYPE, AutoBurn.CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) context.enqueueWork(() -> autoBurn(player, payload));
        });
        r.playToClient(Telemetry.TYPE, Telemetry.CODEC, (payload, context) -> context.enqueueWork(() -> clientReceiver.accept(payload)));
    }

    private static void input(ServerPlayer player, Input in) {
        ServerSubLevel ship = Flight.shipOf(player);
        if (ship == null || !Flight.isPiloting(player, ship)) return;
        Craft c = Flight.craft(ship);
        if (c == null) return;
        c.pitch = clamp(in.pitch());
        c.yaw = clamp(in.yaw());
        c.roll = clamp(in.roll());
        // the throttle by hand takes over from the auto burn
        if (c.autoBurn && in.throttle() != HOLD) {
            Flight.stopAutoBurn(c);
            player.displayClientMessage(net.minecraft.network.chat.Component.literal("Auto burn off (throttle by hand)."), false);
        }
        switch (in.throttle()) {
            case UP -> c.throttle = Math.min(1.0, c.throttle + 0.025);
            case DOWN -> c.throttle = Math.max(0.0, c.throttle - 0.025);
            case CUT -> c.throttle = 0.0;
            case FULL -> c.throttle = 1.0;
            default -> {}
        }
        c.lastInputTick = player.serverLevel().getGameTime();
        c.pilot = player.getUUID();
    }

    private static void hold(ServerPlayer player, HoldSet in) {
        ServerSubLevel ship = Flight.shipOf(player);
        if (ship == null || !Flight.isPiloting(player, ship)) return;
        Craft c = Flight.craft(ship);
        Craft.Hold[] all = Craft.Hold.values();
        if (c == null || in.mode() < 0 || in.mode() >= all.length) return;
        c.hold = all[in.mode()];
        if (c.hold == Craft.Hold.MANEUVER && !c.nodeActive) c.hold = Craft.Hold.OFF;
        if (c.autoBurn && c.hold != Craft.Hold.MANEUVER) {
            Flight.stopAutoBurn(c);
            player.displayClientMessage(net.minecraft.network.chat.Component.literal("Auto burn off (another hold chosen)."), false);
        }
    }

    /** Auto burn on or off (Dec 5): Flight.autoBurn flies the maneuver node. */
    private static void autoBurn(ServerPlayer player, AutoBurn in) {
        ServerSubLevel ship = Flight.shipOf(player);
        if (ship == null || !Flight.isPiloting(player, ship)) return;
        Craft c = Flight.craft(ship);
        if (c == null) return;
        if (!in.on()) {
            if (c.autoBurn) player.displayClientMessage(net.minecraft.network.chat.Component.literal("Auto burn off."), false);
            Flight.stopAutoBurn(c);
            return;
        }
        if (!c.nodeActive) { player.displayClientMessage(net.minecraft.network.chat.Component.literal("Auto burn needs a maneuver node."), false); return; }
        if (!(c.maxAccel > 0)) { player.displayClientMessage(net.minecraft.network.chat.Component.literal("Auto burn needs engines that can fire."), false); return; }
        c.autoBurn = true;
        c.autoBurning = false;
        c.hold = Craft.Hold.MANEUVER;
        double left = c.nodeDv.sub(c.nodeApplied).length();
        player.displayClientMessage(net.minecraft.network.chat.Component.literal(String.format(
                "Auto burn on: %.2f m/s, about %.0f s of burn starting %.0f s before the node. Throttle keys or B take over.",
                left, left / c.maxAccel, 0.5 * left / c.maxAccel)), false);
    }

    private static void node(ServerPlayer player, NodeSet in) {
        ServerSubLevel ship = Flight.shipOf(player);
        if (ship == null) return;
        Craft c = Flight.craft(ship);
        double mu = Flight.muFor(player.serverLevel(), ship);
        if (c == null || !Double.isFinite(mu)) return;
        Flight.setNode(mu, c, in.active(), in.time(), in.pro(), in.nrm(), in.rad());
    }

    private static float clamp(float f) {
        return Float.isFinite(f) ? Math.max(-1f, Math.min(1f, f)) : 0f;
    }

    static void sendTelemetry(ServerLevel level, PlanetFrame pf, ServerSubLevel ship, Craft c, double t) {
        if (c.latest == null) return;
        D3 r = c.latest.r(), v = c.latest.v();
        sendTelemetry(level, ship, c, t, pf.mu, pf.radius, pf.datumY, pf.omega, Flight.atmosphereTop(level),
                pf.surfaceVelocity(r, v, t).length(), pf.atlas.circumference());
    }

    /** Telemetry with the body's numbers given explicitly (the space dimension: the bubble's reference body). */
    static void sendTelemetry(ServerLevel level, ServerSubLevel ship, Craft c, double t, double mu, double radius, double datumY,
                              double omega, double atmosphereTop, double surface, int circumference) {
        if (c.latest == null) return;
        D3 r = c.latest.r(), v = c.latest.v();
        D3 rem = c.nodeActive ? c.nodeDv.sub(c.nodeApplied) : D3.ZERO;
        D3 h = c.headingInertial, up = c.topInertial;
        for (ServerPlayer p : level.players()) {
            if (Flight.shipOf(p) != ship) continue;
            PacketDistributor.sendToPlayer(p, new Telemetry(t, r.x(), r.y(), r.z(), v.x(), v.y(), v.z(),
                    mu, radius, datumY, omega, atmosphereTop, surface,
                    (float) c.throttle, (byte) c.mode.ordinal(), Flight.isPiloting(p, ship), circumference,
                    (byte) c.hold.ordinal(), c.engines, c.mass, c.maxAccel,
                    c.nodeActive, c.nodeTime, c.nodePro, c.nodeNrm, c.nodeRad, rem.x(), rem.y(), rem.z(),
                    (float) c.holdErrorDeg, h == null ? Double.NaN : h.x(), h == null ? 0 : h.y(), h == null ? 0 : h.z(),
                    up == null ? Double.NaN : up.x(), up == null ? 0 : up.y(), up == null ? 0 : up.z(), c.autoState,
                    Double.isInfinite(c.deltaV) ? -1 : c.fuel, c.fuelCapacity, Double.isInfinite(c.deltaV) ? -1 : c.deltaV, c.shipName));
        }
    }
}
