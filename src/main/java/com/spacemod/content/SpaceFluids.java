package com.spacemod.content;

import com.spacemod.SpaceMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.fluids.BaseFlowingFluid;
import net.neoforged.neoforge.fluids.FluidType;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

/**
 * Rocket Fuel (Dec 11): what Thrusters burn. A fluid made in a Create Mixer (see
 * data/spacemod/recipe/mixing/rocket_fuel.json), kept in Create Fluid Tanks on the ship; see
 * flight/Fuel. It also has a bucket and pours out like any fluid.
 */
public final class SpaceFluids {
    private SpaceFluids() {}

    public static final DeferredRegister<FluidType> FLUID_TYPES = DeferredRegister.create(NeoForgeRegistries.Keys.FLUID_TYPES, SpaceMod.MODID);
    public static final DeferredRegister<Fluid> FLUIDS = DeferredRegister.create(Registries.FLUID, SpaceMod.MODID);

    public static final DeferredHolder<FluidType, FluidType> ROCKET_FUEL_TYPE = FLUID_TYPES.register("rocket_fuel", () -> new FluidType(
            FluidType.Properties.create().descriptionId("block.spacemod.rocket_fuel").density(800).viscosity(1200).canExtinguish(false)
                    .canConvertToSource(false).supportsBoating(true)));

    public static final DeferredHolder<Fluid, BaseFlowingFluid.Source> ROCKET_FUEL = FLUIDS.register("rocket_fuel",
            () -> new BaseFlowingFluid.Source(properties()));
    public static final DeferredHolder<Fluid, BaseFlowingFluid.Flowing> ROCKET_FUEL_FLOWING = FLUIDS.register("flowing_rocket_fuel",
            () -> new BaseFlowingFluid.Flowing(properties()));

    public static final DeferredBlock<LiquidBlock> ROCKET_FUEL_BLOCK = SpaceBlocks.BLOCKS.register("rocket_fuel",
            () -> new LiquidBlock(ROCKET_FUEL.get(), BlockBehaviour.Properties.ofFullCopy(Blocks.WATER)));
    public static final DeferredItem<BucketItem> ROCKET_FUEL_BUCKET = SpaceBlocks.ITEMS.register("rocket_fuel_bucket",
            () -> new BucketItem(ROCKET_FUEL.get(), new Item.Properties().craftRemainder(Items.BUCKET).stacksTo(1)));

    /** Its colour (ARGB): pale amber, like kerosene; the client tints water's textures with it. */
    public static final int COLOUR = 0xE8E0B040;

    private static BaseFlowingFluid.Properties properties() {
        return new BaseFlowingFluid.Properties(ROCKET_FUEL_TYPE, ROCKET_FUEL, ROCKET_FUEL_FLOWING)
                .bucket(ROCKET_FUEL_BUCKET).block(ROCKET_FUEL_BLOCK).slopeFindDistance(3).levelDecreasePerBlock(2);
    }

    public static void register(IEventBus modBus) {
        FLUID_TYPES.register(modBus);
        FLUIDS.register(modBus);
    }
}
