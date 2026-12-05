package com.spacemod.planet;

import com.spacemod.SpaceMod;
import com.spacemod.seam.PlayerView;
import com.spacemod.seam.Seam;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * The player's real position on the planet and how their own view is laid out, sent by the
 * server a few times a second. Client coordinates on a round planet are the player's own flat
 * layout (they keep counting past seams and are turned after crossing cube edges), so the client
 * can't work any of this out itself.
 *
 * @param lat        real latitude (degrees)
 * @param lon        real longitude (degrees)
 * @param face       the cube face the player is really on ("-" if none)
 * @param home       the face the player's view is anchored on ("-" if no view)
 * @param r          quarter turns of the view's home-to-client map
 * @param tx         its X shift
 * @param tz         its Z shift
 * @param cornerX    active corner of the home face: -1 west, +1 east, 0 none
 * @param cornerZ    -1 north, +1 south, 0 none
 * @param divider    seam behind that corner, in {@link Chart#DIVIDER_STEP} degree steps in
 *                   client coordinates (0 = +X, turning toward +Z), or -1
 * @param northX     true north as a unit direction in client coordinates (0, 0 at a pole)
 * @param northZ
 * @param clientX    where the server had the player in client coordinates when this was sent
 *                   (lets the client tell when a teleport has made this description stale)
 * @param clientZ
 */
public record TruePosition(double lat, double lon, String face, String home, int r, long tx, long tz,
                           int cornerX, int cornerZ, int divider, float northX, float northZ,
                           double clientX, double clientZ)
        implements CustomPacketPayload {
    public static final Type<TruePosition> TYPE = new Type<>(SpaceMod.id("true_position"));
    public static final StreamCodec<FriendlyByteBuf, TruePosition> CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeDouble(p.lat);
                buf.writeDouble(p.lon);
                buf.writeUtf(p.face);
                buf.writeUtf(p.home);
                buf.writeVarInt(p.r);
                buf.writeLong(p.tx);
                buf.writeLong(p.tz);
                buf.writeVarInt(p.cornerX);
                buf.writeVarInt(p.cornerZ);
                buf.writeVarInt(p.divider);
                buf.writeFloat(p.northX);
                buf.writeFloat(p.northZ);
                buf.writeDouble(p.clientX);
                buf.writeDouble(p.clientZ);
            },
            buf -> new TruePosition(buf.readDouble(), buf.readDouble(), buf.readUtf(), buf.readUtf(),
                    buf.readVarInt(), buf.readLong(), buf.readLong(), buf.readVarInt(), buf.readVarInt(),
                    buf.readVarInt(), buf.readFloat(), buf.readFloat(), buf.readDouble(), buf.readDouble()));

    /** Latest value received on the client (and when). */
    public static volatile TruePosition latest;
    public static volatile long receivedAt;

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** The latest value if it is less than 2 seconds old, else null. */
    public static TruePosition fresh() {
        TruePosition t = latest;
        return t != null && System.currentTimeMillis() - receivedAt < 2000 ? t : null;
    }

    /** The player's view as a chart (resolves client chunks like the server does), or null. */
    public Chart chart(Atlas atlas) {
        RigidMap m = toClient();
        if (m == null) return null;
        try {
            return Chart.of(atlas, CubeSphere.Face.valueOf(home), m, cornerX, cornerZ, divider);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The view's home-to-client map, or null if there is no view. */
    public RigidMap toClient() {
        return home.equals("-") ? null : new RigidMap(r, tx, tz);
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("3").optional().playToClient(TYPE, CODEC, (payload, context) -> {
            long nowMs = System.currentTimeMillis();
            if (receivedAt != 0 && nowMs - receivedAt > 1000) {
                SpaceMod.LOGGER.info("[seat] client: map position arrived {} ms after the previous one (sent every 250 ms)", nowMs - receivedAt);
            }
            latest = payload;
            receivedAt = nowMs;
        });
    }

    private static final java.util.Map<ServerPlayer, Chart.Key> LAST_SENT = new java.util.WeakHashMap<>();
    private static final java.util.Map<ServerPlayer, Boolean> IN_PLOT = new java.util.WeakHashMap<>();

    /** Diagnostics: every time a player gets on or off a seat (vehicle), where both were. */
    @SubscribeEvent
    public static void onMount(net.neoforged.neoforge.event.entity.EntityMountEvent event) {
        if (!(event.getEntityMounting() instanceof ServerPlayer player)) return;
        var veh = event.getEntityBeingMounted();
        SpaceMod.LOGGER.info("[seat] {} {} {} at {} {} {} (player at {} {} {}, game time {})",
                player.getGameProfile().getName(), event.isMounting() ? "sat down on" : "got off",
                veh == null ? "?" : veh.getType().toShortString(),
                veh == null ? "-" : String.format("%.1f", veh.getX()), veh == null ? "-" : String.format("%.1f", veh.getY()), veh == null ? "-" : String.format("%.1f", veh.getZ()),
                String.format("%.1f", player.getX()), String.format("%.1f", player.getY()), String.format("%.1f", player.getZ()),
                player.level().getGameTime());
    }

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        // Every 5 ticks, and at once when the view changes: the client bends corners with it
        // (client/corner), and the server re-sends chunks laid out for the new view right away.
        PlayerView pv = Seam.existingView(player);
        Chart.Key nowKey = pv == null ? null : pv.chart.key();
        boolean changed = nowKey != null && !nowKey.equals(LAST_SENT.get(player));
        if (player.tickCount % 5 != 0 && !changed) return;
        if (nowKey != null) LAST_SENT.put(player, nowKey);
        Planet planet = Planets.round(player.level().dimension());
        if (planet == null) return;
        boolean inPlot = !Seam.foldableZ(player.getZ());
        if (inPlot != Boolean.TRUE.equals(IN_PLOT.get(player))) {
            IN_PLOT.put(player, inPlot);
            var veh = player.getVehicle();
            SpaceMod.LOGGER.info("[seat] {} position {} the ship plots (no map position sent while there): at {} {} {}, riding {}{}",
                    player.getGameProfile().getName(), inPlot ? "ENTERED" : "left",
                    String.format("%.1f", player.getX()), String.format("%.1f", player.getY()), String.format("%.1f", player.getZ()),
                    veh == null ? "nothing" : veh.getType().toShortString(),
                    veh == null ? "" : String.format(" at %.1f %.1f %.1f", veh.getX(), veh.getY(), veh.getZ()));
        }
        if (inPlot) return;
        CubeSphere s = planet.sphere();
        CubeSphere.Face f = s.faceAt(player.getX(), player.getZ());
        double lat = s.latitude(player.getX(), player.getZ()), lon = s.longitude(player.getX(), player.getZ());

        String home = "-";
        int r = 0, cx = 0, cz = 0, divider = -1;
        long tx = 0, tz = 0;
        float nx = 0, nz = 0;
        double pcx = player.getX(), pcz = player.getZ();
        PlayerView v = Seam.existingView(player);
        if (v != null) {
            Chart chart = v.chart;
            Chart.Key key = chart.key();
            home = key.home().name();
            r = key.toClient().r;
            tx = key.toClient().tx;
            tz = key.toClient().tz;
            cx = key.cornerX();
            cz = key.cornerZ();
            divider = key.divider();
            // true north in client coordinates: the direction latitude grows fastest, sampled
            // through the player's own view (so it is right across seams and turned edges)
            double px = v.clientX, pz = v.clientZ;
            pcx = px;
            pcz = pz;
            double gx = latitude(s, chart, px + 1, pz) - latitude(s, chart, px - 1, pz);
            double gz = latitude(s, chart, px, pz + 1) - latitude(s, chart, px, pz - 1);
            double len = Math.hypot(gx, gz);
            if (len > 1e-9 && Math.abs(lat) < 89.9) {
                nx = (float) (gx / len);
                nz = (float) (gz / len);
            }
        }
        PacketDistributor.sendToPlayer(player, new TruePosition(lat, lon, f == null ? "-" : f.name(),
                home, r, tx, tz, cx, cz, divider, nx, nz, pcx, pcz));
    }

    private static double latitude(CubeSphere s, Chart chart, double clientX, double clientZ) {
        double[] c = chart.toCanonical(clientX, clientZ);
        return s.latitude(c[0], c[1]);
    }
}
