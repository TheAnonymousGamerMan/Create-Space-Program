package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Orbit;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.planet.Planets;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Every spacecraft's orbit around each round planet, once a second, to every player, for the world map:
 * loaded crafts from their live state, unloaded coasting ones from the registry. States are in the
 * planet's inertial frame (PlanetFrame / FlightStep convention) at time t. Ships resting on the
 * ground or hopping low are left out: only orbits (periapsis above the surface) and anything more
 * than 200 m up.
 */
public record OrbitList(ResourceLocation dimension, double mu, double radius, List<Entry> entries) implements CustomPacketPayload {
    public record Entry(String label, double t, double rx, double ry, double rz, double vx, double vy, double vz) {
        static final StreamCodec<ByteBuf, Entry> CODEC = new StreamCodec<>() {
            @Override
            public Entry decode(ByteBuf b) {
                return new Entry(ByteBufCodecs.STRING_UTF8.decode(b), b.readDouble(), b.readDouble(), b.readDouble(), b.readDouble(),
                        b.readDouble(), b.readDouble(), b.readDouble());
            }

            @Override
            public void encode(ByteBuf b, Entry e) {
                ByteBufCodecs.STRING_UTF8.encode(b, e.label);
                b.writeDouble(e.t); b.writeDouble(e.rx); b.writeDouble(e.ry); b.writeDouble(e.rz);
                b.writeDouble(e.vx); b.writeDouble(e.vy); b.writeDouble(e.vz);
            }
        };

        public Kepler.State state() { return new Kepler.State(new D3(rx, ry, rz), new D3(vx, vy, vz)); }
    }

    public static final Type<OrbitList> TYPE = new Type<>(SpaceMod.id("orbit_list"));
    public static final StreamCodec<ByteBuf, OrbitList> CODEC = StreamCodec.composite(
            ResourceLocation.STREAM_CODEC, OrbitList::dimension,
            ByteBufCodecs.DOUBLE, OrbitList::mu,
            ByteBufCodecs.DOUBLE, OrbitList::radius,
            Entry.CODEC.apply(ByteBufCodecs.list(256)), OrbitList::entries,
            OrbitList::new);

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }

    /** Client-side receiver (set by the client mod). */
    public static java.util.function.Consumer<OrbitList> clientReceiver = o -> {};

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToClient(TYPE, CODEC, (payload, context) -> context.enqueueWork(() -> clientReceiver.accept(payload)));
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (event.getServer().getTickCount() % 20 != 7) return;
        for (ServerLevel level : event.getServer().getAllLevels()) {
            // every round planet, to every player: the map can focus another planet and show its orbits
            if (Planets.round(level.dimension()) == null) continue;
            PlanetFrame pf = Flight.frame(level);
            if (pf == null) continue;
            List<Entry> list = new ArrayList<>();
            Set<java.util.UUID> seen = new HashSet<>();
            // the Sun (Dec 2): its list is in real gravity's speeds, like ships round it in space;
            // ships in its own dimension fly at capped gravity's (HandOff.speedScale), so scale them
            com.spacemod.orbit.SolarSystem.Body self = com.spacemod.orbit.Celestial.bodyOf(level.dimension());
            final double k = com.spacemod.space.HandOff.speedScale(self, pf);
            final double mu = k == 1.0 ? pf.mu : self.mu;
            for (var e : Flight.craftsIn(level)) {
                Craft c = e.getValue();
                if (c.latest == null) continue;
                seen.add(e.getKey().getUniqueId());
                var reg = SpacecraftRegistry.get(level.getServer()).get(e.getKey().getUniqueId());
                add(list, pf, mu, label(e.getKey().getUniqueId(), !c.shipName.isEmpty() ? c.shipName : reg == null ? "" : reg.name), c.latestTime, real(c.latest, k));
            }
            // ships in space whose bubble orbits this planet (their state is about it, in its local frame)
            ServerLevel space = level.getServer().getLevel(com.spacemod.space.SpaceBubbles.SPACE);
            String bodyName = com.spacemod.orbit.Celestial.bodyOf(level.dimension()).name;
            if (space != null) {
                for (var e : Flight.craftsIn(space)) {
                    Craft c = e.getValue();
                    if (c.latest == null || !bodyName.equals(c.spaceRef)) continue;
                    seen.add(e.getKey().getUniqueId());
                    var reg = SpacecraftRegistry.get(level.getServer()).get(e.getKey().getUniqueId());
                    add(list, pf, mu, label(e.getKey().getUniqueId(), !c.shipName.isEmpty() ? c.shipName : reg == null ? "" : reg.name), c.latestTime, c.latest);
                }
                // unloaded ships in space: their last saved canonical state (two-body about that body)
                com.spacemod.space.BubbleData bd = com.spacemod.space.BubbleData.get(space);
                for (var st : bd.shipStates.entrySet()) {
                    var s = st.getValue();
                    if (seen.contains(st.getKey()) || !bodyName.equals(s.ref())) continue;
                    var body = com.spacemod.orbit.Celestial.system().byName(s.ref());
                    if (body == null) continue;
                    com.spacemod.orbit.D3 r = body.toLocal(s.r().sub(body.position(s.t())));
                    com.spacemod.orbit.D3 v = body.toLocal(s.v().sub(body.velocity(s.t())));
                    seen.add(st.getKey());
                    var reg = SpacecraftRegistry.get(level.getServer()).get(st.getKey());
                    add(list, pf, mu, label(st.getKey(), reg == null ? "" : reg.name), s.t(), new Kepler.State(r, v));
                }
            }
            for (var reg : SpacecraftRegistry.get(level.getServer()).all()) {
                if (!reg.rails || seen.contains(reg.id) || !reg.dimension.equals(level.dimension().location().toString())) continue;
                add(list, pf, mu, label(reg.id, reg.name), reg.epoch, real(reg.orbit(), k));
            }
            OrbitList packet = new OrbitList(level.dimension().location(), mu, pf.radius, list);
            if (list.isEmpty() && level.players().isEmpty()) continue;
            for (ServerPlayer p : event.getServer().getPlayerList().getPlayers()) PacketDistributor.sendToPlayer(p, packet);
        }
    }

    private static String label(java.util.UUID id, String name) {
        return name == null || name.isEmpty() ? id.toString().substring(0, 8) : name;
    }

    /** A state at capped gravity's speeds back to real gravity's (k = HandOff.speedScale; 1 changes nothing). */
    private static Kepler.State real(Kepler.State s, double k) {
        return s == null || k == 1.0 ? s : new Kepler.State(s.r(), s.v().scale(1.0 / k));
    }

    private static void add(List<Entry> list, PlanetFrame pf, double mu, String label, double t, Kepler.State s) {
        if (s == null || list.size() >= 256) return;
        double alt = s.r().length() - pf.radius;
        Orbit o;
        try { o = Orbit.of(mu, s.r(), s.v()); } catch (RuntimeException ex) { return; }
        if (!(o.rp > pf.radius || alt > 200)) return;
        list.add(new Entry(label, t, s.r().x(), s.r().y(), s.r().z(), s.v().x(), s.v().y(), s.v().z()));
    }
}
