package com.spacemod.content;

import com.spacemod.SpaceMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Spacecraft parts. */
public final class SpaceBlocks {
    private SpaceBlocks() {}

    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(SpaceMod.MODID);
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(SpaceMod.MODID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, SpaceMod.MODID);
    public static final DeferredRegister<CreativeModeTab> TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, SpaceMod.MODID);

    public static final DeferredBlock<FlightComputerBlock> FLIGHT_COMPUTER = BLOCKS.register("flight_computer",
            () -> new FlightComputerBlock(BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(3.0f, 6.0f)
                    .sound(SoundType.METAL).requiresCorrectToolForDrops().lightLevel(s -> 5)));

    /**
     * Bottom of the Thruster, its bell; it sets the Thruster's tier (Dec 10): iron (thruster_base, as
     * before), diamond, brass, netherite. See ThrusterTier.
     */
    public static final DeferredBlock<ThrusterBaseBlock> THRUSTER_BASE = thrusterBase("thruster_base", ThrusterTier.IRON, MapColor.METAL, 3.0f);
    public static final DeferredBlock<ThrusterBaseBlock> THRUSTER_BASE_DIAMOND = thrusterBase("thruster_base_diamond", ThrusterTier.DIAMOND, MapColor.DIAMOND, 4.0f);
    public static final DeferredBlock<ThrusterBaseBlock> THRUSTER_BASE_BRASS = thrusterBase("thruster_base_brass", ThrusterTier.BRASS, MapColor.GOLD, 4.0f);
    public static final DeferredBlock<ThrusterBaseBlock> THRUSTER_BASE_NETHERITE = thrusterBase("thruster_base_netherite", ThrusterTier.NETHERITE, MapColor.COLOR_BLACK, 6.0f);

    private static DeferredBlock<ThrusterBaseBlock> thrusterBase(String id, ThrusterTier tier, MapColor colour, float hardness) {
        return BLOCKS.register(id, () -> new ThrusterBaseBlock(BlockBehaviour.Properties.of().mapColor(colour).strength(hardness, 6.0f)
                .sound(tier == ThrusterTier.NETHERITE ? SoundType.NETHERITE_BLOCK : SoundType.METAL).requiresCorrectToolForDrops().noOcclusion(), tier));
    }

    /** Weather Radar: turned by a Create shaft from below; see WeatherRadarBlock. */
    public static final DeferredBlock<WeatherRadarBlock> WEATHER_RADAR = BLOCKS.register("weather_radar",
            () -> new WeatherRadarBlock(BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(3.0f, 6.0f)
                    .sound(SoundType.METAL).requiresCorrectToolForDrops().noOcclusion()));

    public static final DeferredItem<BlockItem> FLIGHT_COMPUTER_ITEM = ITEMS.registerSimpleBlockItem(FLIGHT_COMPUTER);
    public static final DeferredItem<BlockItem> THRUSTER_BASE_ITEM = ITEMS.registerSimpleBlockItem(THRUSTER_BASE);
    public static final DeferredItem<BlockItem> THRUSTER_BASE_DIAMOND_ITEM = ITEMS.registerSimpleBlockItem(THRUSTER_BASE_DIAMOND);
    public static final DeferredItem<BlockItem> THRUSTER_BASE_BRASS_ITEM = ITEMS.registerSimpleBlockItem(THRUSTER_BASE_BRASS);
    public static final DeferredItem<BlockItem> THRUSTER_BASE_NETHERITE_ITEM = ITEMS.registerSimpleBlockItem(THRUSTER_BASE_NETHERITE);
    /** The base's gimbal (Dec 10): the nozzle's tilt, drawn by ThrusterBaseRenderer; every tier. */
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ThrusterBaseBlockEntity>> THRUSTER_BASE_BE =
            BLOCK_ENTITIES.register("thruster_base", () -> BlockEntityType.Builder.of(ThrusterBaseBlockEntity::new,
                    THRUSTER_BASE.get(), THRUSTER_BASE_DIAMOND.get(), THRUSTER_BASE_BRASS.get(), THRUSTER_BASE_NETHERITE.get()).build(null));

    /** Top of the Thruster: on a Thruster Base it makes an engine (Dec 2); see ThrusterTopBlockEntity. */
    public static final DeferredBlock<ThrusterTopBlock> THRUSTER_TOP = BLOCKS.register("thruster_top",
            () -> new ThrusterTopBlock(BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(3.0f, 6.0f)
                    .sound(SoundType.METAL).requiresCorrectToolForDrops().noOcclusion()));
    public static final DeferredItem<BlockItem> THRUSTER_TOP_ITEM = ITEMS.registerSimpleBlockItem(THRUSTER_TOP);
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ThrusterTopBlockEntity>> THRUSTER_TOP_BE =
            BLOCK_ENTITIES.register("thruster_top", () -> BlockEntityType.Builder.of(ThrusterTopBlockEntity::new, THRUSTER_TOP.get()).build(null));
    public static final DeferredItem<BlockItem> WEATHER_RADAR_ITEM = ITEMS.registerSimpleBlockItem(WEATHER_RADAR);

    /** Reaction Wheel (Dec 11): more turning torque for the ship's Flight Computer; see ReactionWheelBlock. */
    public static final DeferredBlock<ReactionWheelBlock> REACTION_WHEEL = BLOCKS.register("reaction_wheel",
            () -> new ReactionWheelBlock(BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(3.0f, 6.0f)
                    .sound(SoundType.METAL).requiresCorrectToolForDrops()));
    public static final DeferredItem<BlockItem> REACTION_WHEEL_ITEM = ITEMS.registerSimpleBlockItem(REACTION_WHEEL);
    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<ReactionWheelBlockEntity>> REACTION_WHEEL_BE =
            BLOCK_ENTITIES.register("reaction_wheel", () -> BlockEntityType.Builder.of(ReactionWheelBlockEntity::new, REACTION_WHEEL.get()).build(null));

    /** Low and High Pressurizers: turned by a Create shaft from below; see PressurizerBlock. */
    public static final DeferredBlock<PressurizerBlock> LOW_PRESSURIZER = BLOCKS.register("low_pressurizer",
            () -> new PressurizerBlock(BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(3.0f, 6.0f)
                    .sound(SoundType.METAL).requiresCorrectToolForDrops().noOcclusion(), -1));
    public static final DeferredBlock<PressurizerBlock> HIGH_PRESSURIZER = BLOCKS.register("high_pressurizer",
            () -> new PressurizerBlock(BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(3.0f, 6.0f)
                    .sound(SoundType.METAL).requiresCorrectToolForDrops().noOcclusion(), 1));
    public static final DeferredItem<BlockItem> LOW_PRESSURIZER_ITEM = ITEMS.registerSimpleBlockItem(LOW_PRESSURIZER);
    public static final DeferredItem<BlockItem> HIGH_PRESSURIZER_ITEM = ITEMS.registerSimpleBlockItem(HIGH_PRESSURIZER);

    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<FlightComputerBlockEntity>> FLIGHT_COMPUTER_BE =
            BLOCK_ENTITIES.register("flight_computer", () -> BlockEntityType.Builder.of(FlightComputerBlockEntity::new, FLIGHT_COMPUTER.get()).build(null));

    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<WeatherRadarBlockEntity>> WEATHER_RADAR_BE =
            BLOCK_ENTITIES.register("weather_radar", () -> BlockEntityType.Builder.of(WeatherRadarBlockEntity::new, WEATHER_RADAR.get()).build(null));
    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<PressurizerBlockEntity>> PRESSURIZER_BE =
            BLOCK_ENTITIES.register("pressurizer", () -> BlockEntityType.Builder.of(PressurizerBlockEntity::new, LOW_PRESSURIZER.get(), HIGH_PRESSURIZER.get()).build(null));

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> TAB = TABS.register("spacecraft", () -> CreativeModeTab.builder()
            .title(Component.translatable("itemGroup.spacemod.spacecraft"))
            .icon(() -> new ItemStack(THRUSTER_TOP_ITEM.get()))
            .displayItems((params, out) -> {
                out.accept(FLIGHT_COMPUTER_ITEM.get());
                out.accept(REACTION_WHEEL_ITEM.get());
                out.accept(SpaceFluids.ROCKET_FUEL_BUCKET.get());
                out.accept(THRUSTER_BASE_ITEM.get());
                out.accept(THRUSTER_BASE_DIAMOND_ITEM.get());
                out.accept(THRUSTER_BASE_BRASS_ITEM.get());
                out.accept(THRUSTER_BASE_NETHERITE_ITEM.get());
                out.accept(THRUSTER_TOP_ITEM.get());
                out.accept(WEATHER_RADAR_ITEM.get());
                out.accept(LOW_PRESSURIZER_ITEM.get());
                out.accept(HIGH_PRESSURIZER_ITEM.get());
                out.accept(GravityBoots.ITEM.get()); // Dec 8
                out.accept(SpaceGear.SPACE_SUIT.get()); // Dec 11
                out.accept(SpaceGear.EVA_JETPACK.get());
            })
            .build());

    public static void register(IEventBus modBus) {
        modBus.addListener(net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent.class, e -> e.enqueueWork(() ->
                com.simibubi.create.api.stress.BlockStressValues.IMPACTS.register(WEATHER_RADAR.get(), () -> {
                    try { return com.spacemod.weather.WeatherConfig.RADAR_STRESS.get(); }
                    catch (IllegalStateException notLoaded) { return 4.0; } // e.g. item tooltips before a world is open
                })));
        modBus.addListener(net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent.class, e -> e.enqueueWork(() -> {
            for (var b : java.util.List.of(LOW_PRESSURIZER.get(), HIGH_PRESSURIZER.get()))
                com.simibubi.create.api.stress.BlockStressValues.IMPACTS.register(b, () -> {
                    try { return com.spacemod.weather.WeatherConfig.PRESSURIZER_STRESS.get(); }
                    catch (IllegalStateException notLoaded) { return 8.0; }
                });
        }));
        SpaceFluids.register(modBus); // Rocket Fuel (Dec 11): adds its block and bucket to BLOCKS and ITEMS
        BLOCKS.register(modBus);
        GravityBoots.MATERIALS.register(modBus); // before the boots item that uses it (Dec 8)
        java.util.Objects.requireNonNull(GravityBoots.ITEM); // loads GravityBoots, which adds the boots to ITEMS
        java.util.Objects.requireNonNull(SpaceGear.SPACE_SUIT); // the space suit and EVA jetpack (Dec 11), likewise
        ITEMS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        TABS.register(modBus);
        com.spacemod.worldgen.GlowstoneSpires.register(modBus); // the Nether's glowstone spires (Dec 8)
    }

    static Item.Properties itemProps() {
        return new Item.Properties();
    }
}
