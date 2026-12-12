package com.spacemod.client;

import com.spacemod.SpaceMod;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.GlobeFrame;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.TruePosition;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Items;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.CustomizeGuiOverlayEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.List;

/**
 * Client-only: the minimap, the real position on the F3 screen (with the client's own
 * coordinates moved to the bottom, since on a round planet they are just the player's private
 * flat layout) and a lat/long readout above the hotbar while holding a compass.
 */
@Mod(value = SpaceMod.MODID, dist = Dist.CLIENT)
public class SpaceModClient {

    public SpaceModClient(IEventBus modEventBus, net.neoforged.fml.ModContainer container) {
        container.registerConfig(net.neoforged.fml.config.ModConfig.Type.CLIENT, com.spacemod.client.corner.CornerConfig.SPEC);
        NeoForge.EVENT_BUS.addListener(com.spacemod.client.corner.CornerTour::registerCommand);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST,
                (net.neoforged.neoforge.client.event.RegisterClientCommandsEvent event) ->
                        com.spacemod.command.HelpCommand.registerLegacyAlias(event.getDispatcher()));
        NeoForge.EVENT_BUS.addListener(MousePacing::register);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, ClientTickEvent.Pre.class,
                e -> MousePacing.Phase.CLIENT_TICK.begin());
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, ClientTickEvent.Post.class,
                e -> MousePacing.Phase.CLIENT_TICK.end());
        modEventBus.addListener(SpaceModClient::registerGuiLayers);
        modEventBus.addListener(SpaceModClient::registerKeys);
        modEventBus.addListener(net.neoforged.neoforge.client.event.RegisterMenuScreensEvent.class,
                e -> e.register(com.spacemod.content.FlightComputerMenu.TYPE.get(), com.spacemod.client.flight.FlightComputerScreen::new));
        modEventBus.addListener(ShipClassWarmup::setup);
        modEventBus.addListener(com.spacemod.client.sky.JupiterTexture::prepare);
        modEventBus.addListener(com.spacemod.client.sky.MoonEffects::register);
        com.spacemod.client.space.OrbitView.init();
        com.spacemod.client.space.HandOffClient.init();
        com.spacemod.client.ChunkWatchClient.init();
        com.spacemod.client.flight.ReentryClient.init();
        com.spacemod.client.sky.GeyserClient.init(); // Enceladus geysers (Dec 6)
        com.spacemod.client.flight.FlightClient.init(modEventBus);
        com.spacemod.client.flight.FrameWatch.init();
        // the distant planet (globe) seen from high up
        container.registerConfig(net.neoforged.fml.config.ModConfig.Type.CLIENT, com.spacemod.client.globe.GlobeConfig.SPEC, "spacemod-globe-client.toml");
        com.spacemod.client.globe.GlobeClient.init();
        container.registerConfig(net.neoforged.fml.config.ModConfig.Type.CLIENT, com.spacemod.client.weather.CloudConfig.SPEC, "spacemod-clouds-client.toml");
        com.spacemod.client.weather.WeatherClient.init();
        modEventBus.addListener(com.spacemod.client.weather.WeatherRadarRenderer::registerModels);
        modEventBus.addListener(net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers.class, e ->
                e.registerBlockEntityRenderer(com.spacemod.content.SpaceBlocks.WEATHER_RADAR_BE.get(), c -> new com.spacemod.client.weather.WeatherRadarRenderer()));
        // the Thruster Base's gimballed bell (Dec 10)
        modEventBus.addListener(net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers.class, e ->
                e.registerBlockEntityRenderer(com.spacemod.content.SpaceBlocks.THRUSTER_BASE_BE.get(), c -> new com.spacemod.client.flight.ThrusterBaseRenderer()));
        // Rocket Fuel (Dec 11): water's textures tinted pale amber, in the world, in buckets and in Create's tanks
        modEventBus.addListener(net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent.class, e -> e.registerFluidType(
                new net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions() {
                    @Override public net.minecraft.resources.ResourceLocation getStillTexture() { return net.minecraft.resources.ResourceLocation.withDefaultNamespace("block/water_still"); }
                    @Override public net.minecraft.resources.ResourceLocation getFlowingTexture() { return net.minecraft.resources.ResourceLocation.withDefaultNamespace("block/water_flow"); }
                    @Override public net.minecraft.resources.ResourceLocation getOverlayTexture() { return net.minecraft.resources.ResourceLocation.withDefaultNamespace("block/water_overlay"); }
                    @Override public int getTintColor() { return com.spacemod.content.SpaceFluids.COLOUR; }
                }, com.spacemod.content.SpaceFluids.ROCKET_FUEL_TYPE.get()));
        // Ponder scenes for the rocket parts (hold W, Dec 11)
        net.createmod.ponder.foundation.PonderIndex.addPlugin(new com.spacemod.client.ponder.SpacePonderPlugin());
        com.spacemod.client.space.FrameShiftClient.init();
        com.spacemod.client.space.VacuumClient.init();
        com.spacemod.client.globe.GlobeRenderer.init();
        NeoForge.EVENT_BUS.addListener(com.spacemod.client.globe.GlobeCommand::register);
        NeoForge.EVENT_BUS.addListener(com.spacemod.client.sky.SkyTest::register); // /csp test sky (Dec 6)
        // the local sky (sun, moon, stars, brightness for where you are), sharing the globe's celestial model
        com.spacemod.client.sky.LocalSkyRenderer.init();
        NeoForge.EVENT_BUS.addListener(com.spacemod.client.sky.SkyCommand::register);
        NeoForge.EVENT_BUS.addListener(SpaceModClient::onDebugText);
        NeoForge.EVENT_BUS.addListener(RenderFrameEvent.Pre.class, e -> TruePosition.paused(Minecraft.getInstance().isPaused()));
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingOut.class, e -> {
            MouseTour.disconnect();
            TruePosition.clear();
            mapLevel = null;
            mapAxes = null;
        });
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> {
            MouseTour.tick();
            Minimap.onClientTick();
            com.spacemod.client.map.MapRecorder.onClientTick();
            com.spacemod.client.corner.CornerTour.onClientTick();
        });
    }

    private static Planet currentRoundPlanet(LocalPlayer player) {
        return Planets.round(player.level().dimension());
    }

    private static GlobeFrame.Axes mapAxes;
    private static net.minecraft.client.multiplayer.ClientLevel mapLevel;
    private static double mapX, mapZ;

    /** Follow the rendered player between server updates, using the server's actual chunk layout. */
    public static TruePosition mapPosition() {
        Minecraft mc = Minecraft.getInstance();
        TruePosition t = TruePosition.fresh();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || t == null) return null;
        Planet planet = currentRoundPlanet(player);
        if (planet == null) return null;
        if (mapLevel != mc.level) {
            mapLevel = mc.level;
            mapAxes = null;
        }
        float pt = mc.getTimer().getGameTimeDeltaPartialTick(true);
        double x = player.xo + (player.getX() - player.xo) * pt;
        double z = player.zo + (player.getZ() - player.zo) * pt;
        if (Math.hypot(x - t.clientX(), z - t.clientZ()) > 48) return t;
        Atlas atlas = Atlas.of(planet.circumference());
        Chart chart = t.chart(atlas);
        if (chart == null) return t;
        mapAxes = GlobeFrame.follow(mapAxes, GlobeFrame.at(chart, atlas.sphere(), x, z),
                Math.hypot(x - mapX, z - mapZ));
        mapX = x;
        mapZ = z;
        double lat = CubeSphere.latitude(mapAxes.up());
        double len = Math.hypot(mapAxes.x().y(), mapAxes.z().y());
        double scale = Math.abs(lat) < 89.9 && len > 1e-9 ? 1 / len : 0;
        return new TruePosition(lat, CubeSphere.longitude(mapAxes.up()), chart.placePoint(x, z).face().name(),
                t.home(), t.r(), t.tx(), t.tz(), t.cornerX(), t.cornerZ(), t.divider(),
                (float) (mapAxes.x().y() * scale), (float) (mapAxes.z().y() * scale), x, z);
    }

    /** Real lat/long from the server's chart. */
    private static String latLon(Planet planet, LocalPlayer player) {
        TruePosition t = mapPosition();
        if (t != null) return Planet.formatLatLonDegrees(t.lat(), t.lon()) + " (" + t.face() + ")";
        return planet.formatLatLon(player.getX(), player.getZ());
    }

    /** Compass bearing of where the player faces, from true north (null if unknown, e.g. at a pole). */
    private static String trueHeading(LocalPlayer player) {
        TruePosition t = mapPosition();
        if (t == null || (t.northX() == 0 && t.northZ() == 0)) return null;
        double yaw = Math.toRadians(player.getYRot());
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);       // facing, client coordinates
        double nx = t.northX(), nz = t.northZ();              // true north, client coordinates
        double ex = -nz, ez = nx;                             // true east: north turned a quarter clockwise
        double bearing = Math.toDegrees(Math.atan2(fx * ex + fz * ez, fx * nx + fz * nz));
        bearing = (bearing + 360.0) % 360.0;
        String[] names = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        return String.format("%.0f° (%s)", bearing, names[(int) Math.round(bearing / 45.0) % 8]);
    }

    private static void onDebugText(CustomizeGuiOverlayEvent.DebugText event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !mc.getDebugOverlay().showDebugScreen()) return;
        Planet planet = currentRoundPlanet(mc.player);
        if (planet == null) return;
        List<String> left = event.getLeft();
        List<String> moved = new ArrayList<>();
        int at = -1;
        for (int i = 0; i < left.size(); i++) {
            String line = left.get(i);
            if (line.startsWith("XYZ:") || line.startsWith("Block:") || line.startsWith("Chunk:") || line.startsWith("Facing:")) {
                if (at < 0) at = i;
                moved.add(line);
                left.remove(i--);
            }
        }
        List<String> real = new ArrayList<>();
        real.add("Planet " + planet.name() + ": " + latLon(planet, mc.player));
        String heading = trueHeading(mc.player);
        if (heading != null) real.add("Heading: " + heading + " from true north");
        if (at < 0) {
            left.add("");
            left.addAll(real);
        } else {
            left.addAll(at, real);
        }
        if (!moved.isEmpty()) {
            left.add("");
            left.add("Client view (not real coordinates):");
            left.addAll(moved);
        }
    }

    private static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(Minimap.OPEN_MAP);
        event.register(Minimap.TOGGLE);
        event.register(Minimap.ZOOM);
        event.register(Minimap.DEBUG);
    }

    private static void registerGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(VanillaGuiLayers.SELECTED_ITEM_NAME, SpaceMod.id("lat_lon"), SpaceModClient::renderCompassReadout);
        event.registerBelow(VanillaGuiLayers.DEBUG_OVERLAY, SpaceMod.id("minimap"), Minimap::render);
    }

    private static void renderCompassReadout(GuiGraphics graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.options.hideGui || mc.getDebugOverlay().showDebugScreen()) return;
        if (!player.isHolding(Items.COMPASS)) return;
        Planet planet = currentRoundPlanet(player);
        if (planet == null) return;

        String text = latLon(planet, player);
        int width = mc.font.width(text);
        int x = (graphics.guiWidth() - width) / 2;
        int y = graphics.guiHeight() - 72;
        graphics.drawString(mc.font, text, x, y, 0xFFFFFF, true);
    }
}
