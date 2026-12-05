package com.spacemod.planet;

import com.spacemod.SpaceMod;
import com.spacemod.worldgen.PlanetDensityFunctions;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.HashMap;
import java.util.Map;

/**
 * Planet sizes are chosen per world: each size is a World Type on the Create World screen
 * (data/spacemod/worldgen/world_preset), whose terrain settings carry the circumference. The
 * world remembers its terrain settings, so the size is read back from them every time the world
 * starts, and sent to each player who joins.
 */
public record PlanetSizes(Map<ResourceLocation, Integer> sizes) implements CustomPacketPayload {
    public static final Type<PlanetSizes> TYPE = new Type<>(SpaceMod.id("planet_sizes"));
    public static final StreamCodec<ByteBuf, PlanetSizes> CODEC = StreamCodec.composite(
            ByteBufCodecs.<ByteBuf, ResourceLocation, Integer, Map<ResourceLocation, Integer>>map(HashMap::new, ResourceLocation.STREAM_CODEC, ByteBufCodecs.VAR_INT),
            PlanetSizes::sizes, PlanetSizes::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToClient(TYPE, CODEC, (payload, context) -> payload.apply());
    }

    private void apply() {
        for (Map.Entry<ResourceLocation, Integer> e : sizes.entrySet()) {
            Planets.setCircumference(ResourceKey.create(Registries.DIMENSION, e.getKey()), e.getValue());
        }
    }

    /** Before any level exists: read each planet's size from this world's dimension settings. */
    @SubscribeEvent
    public static void onServerAboutToStart(ServerAboutToStartEvent event) {
        configure(event.getServer());
    }

    public static void configure(MinecraftServer server) {
        var stems = server.registryAccess().registryOrThrow(Registries.LEVEL_STEM);
        for (Planet p : Planets.ALL) {
            if (p.circumference() <= 0) continue; // flat by design
            LevelStem stem = stems.get(ResourceKey.create(Registries.LEVEL_STEM, p.dimension().location()));
            if (stem == null) continue;
            ChunkGenerator gen = stem.generator();
            int c = gen instanceof NoiseBasedChunkGenerator noise
                    ? PlanetDensityFunctions.circumference(noise.generatorSettings().value()) : 0;
            // the game-test server always makes a Superflat world; the tests use the default size
            if (c == 0 && server instanceof net.minecraft.gametest.framework.GameTestServer) continue;
            Planets.setCircumference(p.dimension(), c);
            SpaceMod.LOGGER.info("Planet {} in this world: {}", p.name(),
                    c > 0 ? "round, equator " + c + " blocks (radius ~" + Math.round(c / (2 * Math.PI)) + ")"
                          : "flat (this world type has no planet terrain)");
        }
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            PacketDistributor.sendToPlayer(player, new PlanetSizes(Planets.sizes()));
        }
    }
}
