package com.spacemod.client.ponder;

import com.spacemod.content.FlightComputerBlock;
import com.spacemod.content.SpaceBlocks;
import com.spacemod.content.ThrusterBaseBlockEntity;
import com.simibubi.create.foundation.ponder.CreateSceneBuilder;
import com.simibubi.create.content.redstone.link.RedstoneLinkBlock;
import com.simibubi.create.content.redstone.link.RedstoneLinkBlockEntity;
import net.createmod.catnip.math.Pointing;
import net.createmod.ponder.api.PonderPalette;
import net.createmod.ponder.api.scene.SceneBuilder;
import net.createmod.ponder.api.scene.SceneBuildingUtil;
import net.createmod.ponder.api.scene.Selection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * The scenes themselves (Dec 11). Text here is the English default; what is shown comes from the
 * lang file (spacemod.ponder.&lt;scene&gt;.text_N, N counting the text() calls in order), so keep both
 * in step when changing a line.
 */
public final class SpacePonderScenes {
    private SpacePonderScenes() {}

    /** thruster.nbt (5 x 6 x 5): plate; Thruster Base at (2,2,2), Top at (2,3,2); 3 x 3 deck at y 4; seat (2,5,2), Flight Computer (2,5,1), Create Fluid Tank (2,5,3). */
    public static void thruster(SceneBuilder scene, SceneBuildingUtil util) {
        scene.title("thruster", "Building a Thruster");
        scene.configureBasePlate(0, 0, 5);
        scene.showBasePlate();
        scene.idle(10);
        BlockPos base = util.grid().at(2, 2, 2), top = util.grid().at(2, 3, 2);
        Selection deck = util.select().fromTo(1, 4, 1, 3, 5, 3);

        scene.world().showSection(util.select().position(base), Direction.DOWN);
        scene.idle(15);
        scene.overlay().showText(70).text("A Thruster starts with a Thruster Base: the bell and nozzle")
                .pointAt(util.vector().blockSurface(base, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(80);

        scene.world().showSection(util.select().position(top), Direction.DOWN);
        scene.idle(15);
        scene.overlay().showText(70).text("Put a Thruster Top on it: the two together are one engine, pushing away from the nozzle")
                .pointAt(util.vector().blockSurface(top, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(80);

        scene.world().showSection(deck, Direction.DOWN);
        scene.idle(15);
        scene.overlay().showText(80).text("On a ship with a Flight Computer, its throttle fires it: R / F up and down, Z full, X off")
                .pointAt(util.vector().topOf(2, 5, 1)).placeNearTarget().attachKeyFrame();
        scene.idle(20);
        Vec3 nozzle = util.vector().of(2.5, 1.9, 2.5);
        scene.effects().emitParticles(nozzle, scene.effects().simpleParticleEmitter(ParticleTypes.FLAME, new Vec3(0, -0.25, 0)), 3, 50);
        scene.effects().emitParticles(nozzle, scene.effects().simpleParticleEmitter(ParticleTypes.LARGE_SMOKE, new Vec3(0, -0.15, 0)), 1, 50);
        scene.idle(70);

        // fuel (Dec 11)
        BlockPos tank = util.grid().at(2, 5, 3);
        scene.overlay().showOutline(PonderPalette.GREEN, tank, util.select().position(tank), 80);
        scene.overlay().showText(80).text("It burns Rocket Fuel from Create Fluid Tanks on the ship. When the fuel runs out, it stops")
                .pointAt(util.vector().blockSurface(tank, Direction.EAST)).placeNearTarget().attachKeyFrame().colored(PonderPalette.GREEN);
        scene.idle(90);

        // the gimbal: the bell swings to help the turn (set the base's tilt; its renderer eases to it)
        scene.overlay().showText(80).text("When you steer, the bell swings a few degrees (gimbals) to help turn the ship")
                .pointAt(util.vector().blockSurface(base, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(10);
        tilt(scene, base, 0.0f, 0.0f, 0.10f);
        scene.idle(25);
        tilt(scene, base, 0.0f, 0.0f, -0.10f);
        scene.idle(25);
        tilt(scene, base, 0.10f, 0.0f, 0.0f);
        scene.idle(25);
        tilt(scene, base, 0.0f, 0.0f, 0.0f);
        scene.idle(20);

        // the tiers
        scene.overlay().showText(90).text("The base's material sets its tier: Iron, Diamond, Brass, Netherite. Each pushes harder, swings further, does better in space and will use less fuel")
                .pointAt(util.vector().blockSurface(base, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(25);
        scene.world().setBlock(base, SpaceBlocks.THRUSTER_BASE_DIAMOND.get().defaultBlockState(), true);
        scene.idle(25);
        scene.world().setBlock(base, SpaceBlocks.THRUSTER_BASE_BRASS.get().defaultBlockState(), true);
        scene.idle(25);
        scene.world().setBlock(base, SpaceBlocks.THRUSTER_BASE_NETHERITE.get().defaultBlockState(), true);
        scene.idle(40);
        scene.overlay().showText(70).text("A better base is made from the one before it, so start with Iron")
                .pointAt(util.vector().blockSurface(base, Direction.WEST)).placeNearTarget();
        scene.idle(80);
        scene.markAsFinished();
    }

    private static void tilt(SceneBuilder scene, BlockPos base, float x, float y, float z) {
        scene.world().modifyBlockEntity(base, ThrusterBaseBlockEntity.class, be -> { be.tx = x; be.ty = y; be.tz = z; });
    }

    /** flight_computer.nbt (5 x 3 x 5): plate; 3 x 3 deck at y 1; seat (2,2,2); Flight Computer (2,2,1) facing north; Create Fluid Tank (2,2,3). */
    public static void flightComputer(SceneBuilder scene, SceneBuildingUtil util) {
        scene.title("flight_computer", "Flying with the Flight Computer");
        scene.configureBasePlate(0, 0, 5);
        scene.showBasePlate();
        scene.idle(10);
        BlockPos fc = util.grid().at(2, 2, 1), seat = util.grid().at(2, 2, 2);
        scene.world().showSection(util.select().fromTo(1, 1, 1, 3, 1, 3), Direction.DOWN);
        scene.idle(10);
        scene.world().showSection(util.select().position(seat), Direction.DOWN);
        scene.idle(10);
        scene.world().showSection(util.select().position(fc), Direction.DOWN);
        scene.idle(5);
        scene.world().showSection(util.select().position(2, 2, 3), Direction.DOWN);
        scene.idle(15);
        scene.overlay().showText(80).text("A Flight Computer makes a ship a spacecraft: orbits and gravity, the throttle and steering")
                .pointAt(util.vector().blockSurface(fc, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(90);

        scene.overlay().showText(80).text("Placed normally, the ship's nose is level, the way the Computer faces")
                .pointAt(util.vector().blockSurface(fc, Direction.NORTH)).placeNearTarget().attachKeyFrame();
        scene.idle(90);
        scene.overlay().showControls(util.vector().topOf(fc), Pointing.DOWN, 60).rightClick().whileSneaking()
                .withItem(new ItemStack(SpaceBlocks.FLIGHT_COMPUTER_ITEM.get()));
        scene.world().modifyBlock(fc, s -> s.setValue(FlightComputerBlock.FACING, Direction.UP).setValue(FlightComputerBlock.TOP, Direction.NORTH), false);
        scene.overlay().showText(80).text("Placed while sneaking, it makes a rocket: nose up, its top towards where you faced")
                .pointAt(util.vector().topOf(fc)).placeNearTarget();
        scene.idle(90);

        scene.overlay().showText(90).text("Sit in a seat on the ship to fly: W / S pitch, A / D yaw, Q / E roll, R / F throttle, M opens the orbit map")
                .pointAt(util.vector().topOf(seat)).placeNearTarget().attachKeyFrame();
        scene.idle(100);
        scene.overlay().showText(80).text("The flight display shows the Rocket Fuel left in the ship's Create Fluid Tanks and the delta-v (change of speed) it can still give")
                .pointAt(util.vector().blockSurface(util.grid().at(2, 2, 3), Direction.EAST)).placeNearTarget().colored(PonderPalette.GREEN);
        scene.idle(90);
        scene.overlay().showText(80).text("It has small reaction wheels inside; add Reaction Wheels to turn heavier ships faster")
                .pointAt(util.vector().blockSurface(fc, Direction.WEST)).placeNearTarget().colored(PonderPalette.BLUE);
        scene.idle(90);

        scene.overlay().showControls(util.vector().topOf(fc), Pointing.DOWN, 55).rightClick();
        scene.overlay().showText(90).text("Right-click the Flight Computer to name your ship. Save to show its name on the flight display and orbit map.")
                .pointAt(util.vector().blockSurface(fc, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(100);
        scene.overlay().showText(105).text("Select the two slots beside Yaw left and copy an iron ingot and redstone dust from your inventory. Save the settings.")
                .pointAt(util.vector().blockSurface(fc, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.overlay().showControls(util.vector().topOf(fc), Pointing.DOWN, 45).withItem(new ItemStack(Items.IRON_INGOT));
        scene.idle(50);
        scene.overlay().showControls(util.vector().topOf(fc), Pointing.DOWN, 45).withItem(new ItemStack(Items.REDSTONE));
        scene.idle(65);
        BlockPos link = util.grid().at(1, 2, 2);
        scene.world().setBlock(link, com.simibubi.create.AllBlocks.REDSTONE_LINK.getDefaultState()
                .setValue(RedstoneLinkBlock.FACING, Direction.UP).setValue(RedstoneLinkBlock.RECEIVER, true), false);
        scene.world().showSection(util.select().position(link), Direction.DOWN);
        scene.idle(10);
        scene.overlay().showText(90).text("Set a Create Redstone Link to receive. Match the two items in the same order on the receiver.")
                .pointAt(util.vector().centerOf(link)).placeNearTarget();
        scene.idle(20);
        scene.world().modifyBlockEntityNBT(util.select().position(link), RedstoneLinkBlockEntity.class,
                tag -> tag.put("FrequencyFirst", new ItemStack(Items.IRON_INGOT).saveOptional(scene.world().getHolderLookupProvider())));
        scene.idle(30);
        scene.world().modifyBlockEntityNBT(util.select().position(link), RedstoneLinkBlockEntity.class,
                tag -> tag.put("FrequencyLast", new ItemStack(Items.REDSTONE).saveOptional(scene.world().getHolderLookupProvider())));
        scene.idle(50);
        scene.overlay().showText(85).text("Hold A to power the receiver while yawing left. Release A to switch it off.")
                .pointAt(util.vector().centerOf(link)).placeNearTarget().attachKeyFrame();
        scene.idle(15);
        scene.world().modifyBlock(link, s -> s.setValue(RedstoneLinkBlock.POWERED, true), false);
        scene.effects().indicateRedstone(link);
        scene.idle(45);
        scene.world().modifyBlock(link, s -> s.setValue(RedstoneLinkBlock.POWERED, false), false);
        scene.idle(35);
        scene.overlay().showText(90).text("Give each direction its own frequency. Throttle sends a signal from 0 to 15 while you pilot.")
                .pointAt(util.vector().topOf(fc)).placeNearTarget().colored(PonderPalette.GREEN);
        scene.idle(100);
        scene.markAsFinished();
    }

    /** reaction_wheel.nbt (5 x 3 x 5): plate; 3 x 3 deck at y 1; seat (2,2,2); Flight Computer (2,2,1) facing north; wheels (1,2,3), (3,2,3). */
    public static void reactionWheel(SceneBuilder scene, SceneBuildingUtil util) {
        scene.title("reaction_wheel", "Turning with Reaction Wheels");
        scene.configureBasePlate(0, 0, 5);
        scene.showBasePlate();
        scene.idle(10);
        BlockPos fc = util.grid().at(2, 2, 1), w1 = util.grid().at(1, 2, 3), w2 = util.grid().at(3, 2, 3);
        scene.world().showSection(util.select().fromTo(1, 1, 1, 3, 1, 3).add(util.select().position(2, 2, 2)).add(util.select().position(fc)), Direction.DOWN);
        scene.idle(15);
        scene.overlay().showText(80).text("A Flight Computer can turn a small ship by itself, slowly")
                .pointAt(util.vector().blockSurface(fc, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(90);

        scene.world().showSection(util.select().position(w1), Direction.DOWN);
        scene.idle(15);
        scene.overlay().showText(80).text("Each Reaction Wheel anywhere on the ship adds turning strength. It needs no power, and any side can face up")
                .pointAt(util.vector().blockSurface(w1, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(90);

        scene.world().showSection(util.select().position(w2), Direction.DOWN);
        scene.idle(15);
        scene.overlay().showText(90).text("The heavier and bigger the ship, the more wheels it needs to turn as fast, up to a top speed")
                .pointAt(util.vector().blockSurface(w2, Direction.EAST)).placeNearTarget().attachKeyFrame();
        scene.idle(100);
        scene.markAsFinished();
    }

    /** rocket_fuel.nbt (5 x 5 x 5): plate; basin (2,1,2), Mechanical Mixer (2,3,2), Creative Motor (2,4,2) facing down; Create Fluid Tank (4,1,2). */
    public static void rocketFuel(SceneBuilder builder, SceneBuildingUtil util) {
        CreateSceneBuilder scene = new CreateSceneBuilder(builder);
        scene.title("rocket_fuel", "Making and Storing Rocket Fuel");
        scene.configureBasePlate(0, 0, 5);
        scene.showBasePlate();
        scene.idle(10);
        BlockPos basin = util.grid().at(2, 1, 2), mixer = util.grid().at(2, 3, 2), tank = util.grid().at(4, 1, 2);
        scene.world().showSection(util.select().position(basin), Direction.DOWN);
        scene.idle(5);
        scene.world().showSection(util.select().fromTo(2, 3, 2, 2, 4, 2), Direction.DOWN);
        scene.idle(10);
        scene.world().setKineticSpeed(util.select().fromTo(2, 3, 2, 2, 4, 2), 32);
        scene.overlay().showText(80).text("Rocket Fuel is made in a Mechanical Mixer over a Basin. It needs no heat")
                .pointAt(util.vector().blockSurface(basin, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(90);
        Vec3 top = util.vector().topOf(basin);
        scene.overlay().showControls(top, Pointing.LEFT, 50).withItem(new ItemStack(Items.COAL));
        scene.overlay().showControls(top, Pointing.DOWN, 50).withItem(new ItemStack(Items.DRIED_KELP));
        scene.overlay().showControls(top, Pointing.RIGHT, 50).withItem(new ItemStack(Items.LAVA_BUCKET));
        scene.overlay().showText(80).text("Put in a coal (or charcoal), a dried kelp and 250 mB of lava: they make 250 mB of Rocket Fuel")
                .pointAt(top).placeNearTarget().attachKeyFrame();
        scene.idle(90);

        scene.world().showSection(util.select().position(tank), Direction.DOWN);
        scene.idle(15);
        scene.overlay().showText(80).text("Pipe it into a Create Fluid Tank, or fill the tank with buckets of Rocket Fuel")
                .pointAt(util.vector().blockSurface(tank, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(20);
        scene.overlay().showControls(util.vector().topOf(tank), Pointing.DOWN, 50).rightClick()
                .withItem(new ItemStack(com.spacemod.content.SpaceFluids.ROCKET_FUEL_BUCKET.get()));
        scene.idle(80);
        scene.overlay().showText(90).text("Put the tanks on your ship: Thrusters burn Rocket Fuel from every Create Fluid Tank on it. One tank block holds 8,000 mB")
                .pointAt(util.vector().blockSurface(tank, Direction.UP)).placeNearTarget().colored(PonderPalette.GREEN);
        scene.idle(100);
        scene.markAsFinished();
    }

    /** weather_radar.nbt (5 x 4 x 5): plate; Creative Motor (2,1,2) up, Weather Radar (2,2,2); casing (3,1,2) (4,1,2); comparator (3,2,2); lamp (4,2,2). */
    public static void weatherRadar(SceneBuilder builder, SceneBuildingUtil util) {
        CreateSceneBuilder scene = new CreateSceneBuilder(builder);
        scene.title("weather_radar", "Watching the Weather with the Radar");
        scene.configureBasePlate(0, 0, 5);
        scene.showBasePlate();
        scene.idle(10);
        BlockPos motor = util.grid().at(2, 1, 2), radar = util.grid().at(2, 2, 2), comparator = util.grid().at(3, 2, 2);
        scene.world().showSection(util.select().position(motor), Direction.DOWN);
        scene.idle(5);
        scene.world().showSection(util.select().position(radar), Direction.DOWN);
        scene.idle(10);
        scene.overlay().showText(70).text("The Weather Radar is driven by a shaft from below")
                .pointAt(util.vector().blockSurface(motor, Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(30);
        scene.world().setKineticSpeed(util.select().fromTo(2, 1, 2, 2, 2, 2), 16);
        scene.idle(50);
        scene.overlay().showText(80).text("While it turns, it sweeps the whole planet's weather. It also works on a ship")
                .pointAt(util.vector().topOf(radar)).placeNearTarget();
        scene.idle(90);
        scene.overlay().showControls(util.vector().topOf(radar), Pointing.DOWN, 60).rightClick();
        scene.overlay().showText(80).text("Right-click it to open its scope: the radar, a weather chart, storms heading your way, and fog")
                .pointAt(util.vector().topOf(radar)).placeNearTarget().attachKeyFrame();
        scene.idle(90);

        scene.world().showSection(util.select().fromTo(3, 1, 2, 4, 2, 2), Direction.WEST);
        scene.idle(15);
        scene.overlay().showText(90).text("A comparator reads the weather at the radar: 0 dry, 1 to 11 rain or snow, 12 to 15 a storm")
                .pointAt(util.vector().blockSurface(comparator, Direction.UP)).placeNearTarget().attachKeyFrame();
        scene.idle(100);
        scene.overlay().showText(90).text("Its Warnings tab can power redstone when a hazard is near or forecast. Without rotation it shows nothing")
                .pointAt(util.vector().blockSurface(radar, Direction.WEST)).placeNearTarget();
        scene.idle(100);
        scene.markAsFinished();
    }

    /** pressurizer.nbt (5 x 3 x 5): plate; Creative Motors (1,1,2) (3,1,2) up; Low Pressurizer (1,2,2), High Pressurizer (3,2,2). */
    public static void pressurizer(SceneBuilder builder, SceneBuildingUtil util) {
        CreateSceneBuilder scene = new CreateSceneBuilder(builder);
        scene.title("pressurizer", "Changing the Weather with Pressurizers");
        scene.configureBasePlate(0, 0, 5);
        scene.showBasePlate();
        scene.idle(10);
        BlockPos low = util.grid().at(1, 2, 2), high = util.grid().at(3, 2, 2);
        scene.world().showSection(util.select().fromTo(1, 1, 2, 1, 2, 2), Direction.DOWN);
        scene.idle(10);
        scene.overlay().showText(80).text("A Low Pressurizer makes a low in the weather where it stands: clouds, rain and storms")
                .pointAt(util.vector().blockSurface(low, Direction.WEST)).placeNearTarget().attachKeyFrame().colored(PonderPalette.BLUE);
        scene.idle(90);
        scene.world().showSection(util.select().fromTo(3, 1, 2, 3, 2, 2), Direction.DOWN);
        scene.idle(10);
        scene.overlay().showText(80).text("A High Pressurizer makes a high: clearer, calmer skies")
                .pointAt(util.vector().blockSurface(high, Direction.EAST)).placeNearTarget().colored(PonderPalette.RED);
        scene.idle(90);
        scene.world().setKineticSpeed(util.select().everywhere(), 16);
        scene.overlay().showText(90).text("Drive them with a shaft from below. The faster they turn, the stronger: 16 RPM is weak, 256 RPM strong, and it costs stress")
                .pointAt(util.vector().blockSurface(util.grid().at(1, 1, 2), Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(50);
        scene.world().setKineticSpeed(util.select().everywhere(), 128);
        scene.idle(50);
        scene.overlay().showText(90).text("The system deepens over about a weather hour, and fills in over a few hours once they stop")
                .pointAt(util.vector().topOf(low)).placeNearTarget();
        scene.idle(100);
        scene.overlay().showText(90).text("Pressurizers close together make one system: lows add up, and a low and a high weaken each other. On a ship, the system follows it")
                .pointAt(util.vector().topOf(high)).placeNearTarget();
        scene.idle(100);
        scene.markAsFinished();
    }

    /** gravity_boots.nbt (5 x 2 x 5): plate; a lodestone (2,1,2). */
    public static void gravityBoots(SceneBuilder scene, SceneBuildingUtil util) {
        scene.title("gravity_boots", "Walking Anywhere with Gravity Boots");
        scene.configureBasePlate(0, 0, 5);
        scene.showBasePlate();
        scene.idle(10);
        ItemStack boots = new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(com.spacemod.SpaceMod.id("gravity_boots")));
        scene.world().createItemEntity(util.vector().centerOf(1, 2, 2), Vec3.ZERO, boots);
        scene.idle(15);
        scene.overlay().showText(90).text("Wear Gravity Boots and you walk, jump and fall with the Overworld's gravity on any world")
                .pointAt(util.vector().centerOf(1, 1, 2)).placeNearTarget().attachKeyFrame();
        scene.idle(100);
        scene.overlay().showText(80).text("High up and in space you still float with your ship, as before. Ships aren't affected")
                .pointAt(util.vector().centerOf(1, 1, 2)).placeNearTarget();
        scene.idle(90);
        scene.world().showSection(util.select().position(2, 1, 2), Direction.DOWN);
        scene.idle(10);
        scene.overlay().showText(90).text("Made from a lodestone over iron boots, between two iron sheets, with redstone under")
                .pointAt(util.vector().blockSurface(util.grid().at(2, 1, 2), Direction.WEST)).placeNearTarget().attachKeyFrame();
        scene.idle(100);
        scene.markAsFinished();
    }
}
