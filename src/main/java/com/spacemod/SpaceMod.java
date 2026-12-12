package com.spacemod;

import com.mojang.logging.LogUtils;
import com.spacemod.command.PlanetCommand;
import com.spacemod.planet.PlanetGravity;
import com.spacemod.planet.PlanetWrapHandler;
import com.spacemod.planet.Planets;
import com.spacemod.worldgen.PlanetDensityFunctions;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

@Mod(SpaceMod.MODID)
public class SpaceMod {
    public static final String MODID = "spacemod";
    public static final Logger LOGGER = LogUtils.getLogger();

    public SpaceMod(IEventBus modEventBus, ModContainer modContainer) {
        // Mod bus: registries
        PlanetDensityFunctions.register(modEventBus);
        modEventBus.addListener(com.spacemod.planet.TruePosition::register);
        modEventBus.addListener(com.spacemod.planet.PlanetSizes::register);
        // Orbital flight: spacecraft parts, pilot/telemetry packets, server settings
        com.spacemod.content.SpaceBlocks.register(modEventBus);
        com.spacemod.content.FlightComputerMenu.MENUS.register(modEventBus);
        modEventBus.addListener(com.spacemod.flight.FlightNet::register);
        modEventBus.addListener(com.spacemod.compat.ShipTrackingSync::register);
        modEventBus.addListener(com.spacemod.flight.OrbitList::register);
        modEventBus.addListener(com.spacemod.planet.MapSurvey::register);
        modEventBus.addListener(com.spacemod.planet.SkyTexture::register);
        modEventBus.addListener(com.spacemod.planet.MapTiles::register);
        modEventBus.addListener(com.spacemod.space.BubbleView::register);
        modEventBus.addListener(com.spacemod.space.HandOffNet::register);
        modEventBus.addListener(com.spacemod.planet.globe.GlobeNet::register);
        modEventBus.addListener(com.spacemod.weather.WeatherNet::register);
        modEventBus.addListener(com.spacemod.space.FrameShift::register);
        modEventBus.addListener(com.spacemod.space.TimeWarp::register);
        modContainer.registerConfig(net.neoforged.fml.config.ModConfig.Type.SERVER, com.spacemod.flight.FlightConfig.SPEC);
        modContainer.registerConfig(net.neoforged.fml.config.ModConfig.Type.SERVER, com.spacemod.weather.WeatherConfig.SPEC, "spacemod-weather-server.toml");

        // Game bus: gameplay
        NeoForge.EVENT_BUS.register(PlanetGravity.class);
        NeoForge.EVENT_BUS.register(PlanetWrapHandler.class);
        NeoForge.EVENT_BUS.register(PlanetCommand.class);
        NeoForge.EVENT_BUS.register(com.spacemod.command.FlightCommand.class);
        NeoForge.EVENT_BUS.register(com.spacemod.flight.DragTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.Weather.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.WeatherCommand.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.RadarTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.FogTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.FrontTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.FrontCommand.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.ChartTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.TroughTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.ForecastTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.WarningTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.PressurizerTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.weather.ThunderTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.MarsTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.SunTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.flight.ThrusterTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.flight.WheelTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.flight.FuelTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.content.SpaceGear.class);
        NeoForge.EVENT_BUS.register(com.spacemod.content.GearTest.class); // /csp test gear // vacuum damage without a suit (Dec 11)
        NeoForge.EVENT_BUS.register(com.spacemod.flight.AutoBurnTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.SunViewTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.flight.NodeLockTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.NetherRules.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.NetherTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.JupiterTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.globe.ReliefTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.JovianTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.SaturnTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.UranusTest.class); // Dec 6
        NeoForge.EVENT_BUS.register(com.spacemod.planet.NeptuneTest.class); // Dec 6
        NeoForge.EVENT_BUS.register(com.spacemod.planet.PlutoTest.class); // Dec 6
        NeoForge.EVENT_BUS.register(com.spacemod.flight.GravityTest.class); // Dec 8
        NeoForge.EVENT_BUS.register(com.spacemod.worldgen.NetherGlowTest.class); // Dec 8
        NeoForge.EVENT_BUS.register(com.spacemod.space.CorrectionTest.class); // Dec 10
        NeoForge.EVENT_BUS.register(com.spacemod.space.MoonReturnTest.class); // Dec 10
        NeoForge.EVENT_BUS.register(com.spacemod.space.ChainTest.class); // Dec 10
        NeoForge.EVENT_BUS.register(com.spacemod.space.MapPathTest.class); // Dec 10
        NeoForge.EVENT_BUS.register(com.spacemod.space.TimeWarp.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.WarpTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.command.HelpCommand.class);
        NeoForge.EVENT_BUS.register(com.spacemod.flight.ChunkStats.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.TruePosition.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.Pregen.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.AheadGen.class);
        NeoForge.EVENT_BUS.register(com.spacemod.flight.OrbitList.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.MapSurvey.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.RejoinSeat.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.globe.GlobeSurvey.class);
        NeoForge.EVENT_BUS.register(com.spacemod.flight.TickWatch.class);
        NeoForge.EVENT_BUS.register(com.spacemod.worldgen.EdgeDecoration.class);
        NeoForge.EVENT_BUS.register(com.spacemod.seam.MemoryReport.class);
        NeoForge.EVENT_BUS.register(com.spacemod.seam.ChartTickets.class);
        NeoForge.EVENT_BUS.register(com.spacemod.seam.MobWatch.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.PlanetSizes.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.ShipTransfer.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.HandOff.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.ChunkBoost.class);
        NeoForge.EVENT_BUS.register(com.spacemod.flight.EvaTelemetry.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.TransferTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.HandOffTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.ChunkTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.TestBots.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.EvaHandOff.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.LifeRules.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.LifeTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.NightTest.class);
        NeoForge.EVENT_BUS.register(com.spacemod.seam.FillerMobs.class);
        NeoForge.EVENT_BUS.register(com.spacemod.planet.LocalBeds.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.SpaceBubbles.class);
        NeoForge.EVENT_BUS.register(com.spacemod.space.SpaceCommand.class);
        NeoForge.EVENT_BUS.register(com.spacemod.flight.OrbitalGravity.class);

        Planets.ALL.forEach(p -> LOGGER.info("Planet {} in {}: {}", p.name(), p.dimension().location(),
                p.isRound() ? "round, default equator " + p.circumference() + " blocks (chosen per world)" : "flat"));
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MODID, path);
    }
}
