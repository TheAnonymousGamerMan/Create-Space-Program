package com.spacemod.content;

import com.spacemod.flight.Flight;
import com.spacemod.flight.FlightConfig;
import com.spacemod.space.SpaceBubbles;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.type.capability.ICuriosItemHandler;
import top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * /spacemod test gear (Dec 11): the Space Suit, EVA Jetpack and Gravity Boots, and Curios. Run as a player.
 * Checks: you have the Curios back, body and feet slots; each item is recognised when put in its Curios
 * slot (and the suit and boots in their armour slot too), and not when taken out; the breathing rule
 * (the Overworld at sea level yes, above its air no; the Nether yes; the space dimension and the Moon no);
 * the vacuum damage type is registered and goes through armour; and a suit stops vacuum from hurting you.
 * Your slots are put back as they were. PASSED or the problems.
 */
public final class GearTest {
    private GearTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("gear").executes(c -> run(c.getSource())))));
    }

    private static int run(CommandSourceStack src) {
        if (!(src.getEntity() instanceof ServerPlayer p)) {
            src.sendFailure(Component.literal("[gear test] run it as a player"));
            return 0;
        }
        List<String> bad = new ArrayList<>();
        List<String> info = new ArrayList<>();

        // Curios slots and wearing
        Optional<ICuriosItemHandler> inv = CuriosApi.getCuriosInventory(p);
        if (inv.isEmpty()) bad.add("no Curios inventory on the player (is Curios installed?)");
        else {
            curio(inv.get(), "body", SpaceGear.SPACE_SUIT.get(), () -> SpaceGear.wearingSuit(p), bad);
            curio(inv.get(), "back", SpaceGear.EVA_JETPACK.get(), () -> SpaceGear.wearingJetpack(p), bad);
            curio(inv.get(), "feet", GravityBoots.ITEM.get(), () -> GravityBoots.wearing(p), bad);
        }
        armour(p, EquipmentSlot.CHEST, SpaceGear.SPACE_SUIT.get(), () -> SpaceGear.wearingSuit(p), bad);
        armour(p, EquipmentSlot.FEET, GravityBoots.ITEM.get(), () -> GravityBoots.wearing(p), bad);

        info.add("equipped after restore: suit=" + SpaceGear.wearingSuit(p)
                + ", jetpack=" + SpaceGear.wearingJetpack(p) + ", boots=" + GravityBoots.wearing(p));

        // breathing
        var server = src.getServer();
        ServerLevel ow = server.getLevel(Level.OVERWORLD);
        if (ow != null) {
            double top = Flight.atmosphereTop(ow);
            if (!SpaceGear.breathable(ow, ow.getSeaLevel() + 2)) bad.add("can't breathe at Overworld sea level");
            if (SpaceGear.breathable(ow, top + 50)) bad.add("can breathe 50 above the Overworld's air (Y " + Math.round(top) + ")");
            info.add("Overworld air ends at Y " + Math.round(top));
        }
        ServerLevel nether = server.getLevel(Level.NETHER);
        if (nether != null && !SpaceGear.breathable(nether, 64)) bad.add("can't breathe in the Nether at Y 64");
        ServerLevel space = server.getLevel(SpaceBubbles.SPACE);
        if (space != null && SpaceGear.breathable(space, 0)) bad.add("can breathe in space");
        ServerLevel moon = server.getLevel(com.spacemod.planet.Planets.MOON.dimension());
        if (moon != null && SpaceGear.breathable(moon, moon.getSeaLevel())) bad.add("can breathe on the Moon");

        // damage type
        var types = server.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE);
        var holder = types.getHolder(SpaceGear.VACUUM);
        if (holder.isEmpty()) bad.add("damage type spacemod:vacuum missing");
        else if (!holder.get().is(DamageTypeTags.BYPASSES_ARMOR)) bad.add("vacuum damage doesn't go through armour");

        // a suit protects (checked in space, where you'd be exposed)
        if (FlightConfig.VACUUM_NEEDS_SUIT.get() && space != null) {
            boolean exposedHere = SpaceGear.exposed(p);
            info.add("here you are " + (exposedHere ? "in vacuum without a suit" : "safe"));
            if (SpaceGear.wearingSuit(p) && exposedHere) bad.add("wearing a suit but still exposed");
        } else info.add("vacuumNeedsSuit is off: no vacuum damage");

        String tail = " (" + String.join("; ", info) + ")";
        if (bad.isEmpty()) src.sendSuccess(() -> Component.literal("[gear test] PASSED" + tail), false);
        else src.sendFailure(Component.literal("[gear test] FAILED: " + String.join("; ", bad) + tail));
        return bad.isEmpty() ? 1 : 0;
    }

    private static void curio(ICuriosItemHandler inv, String slot, Item item, java.util.function.BooleanSupplier worn, List<String> bad) {
        Optional<ICurioStacksHandler> h = inv.getStacksHandler(slot);
        if (h.isEmpty() || h.get().getSlots() < 1) {
            bad.add("no usable Curios " + slot + " slot");
            return;
        }
        var stacks = h.get().getStacks();
        ItemStack old = stacks.getStackInSlot(0).copy();
        boolean elsewhere;
        try {
            stacks.setStackInSlot(0, ItemStack.EMPTY);
            elsewhere = worn.getAsBoolean(); // e.g. worn as armour already
            stacks.setStackInSlot(0, new ItemStack(item));
            if (!worn.getAsBoolean()) bad.add(item.getDescription().getString() + " not seen in the Curios " + slot + " slot");
            stacks.setStackInSlot(0, ItemStack.EMPTY);
            if (!elsewhere && worn.getAsBoolean()) bad.add(item.getDescription().getString() + " still seen after leaving the " + slot + " slot");
        } finally {
            stacks.setStackInSlot(0, old);
        }
        if (worn.getAsBoolean() != (elsewhere || old.is(item)))
            bad.add(item.getDescription().getString() + " detection incorrect after restoring the " + slot + " slot");
    }

    private static void armour(ServerPlayer p, EquipmentSlot slot, Item item, java.util.function.BooleanSupplier worn, List<String> bad) {
        ItemStack old = p.getItemBySlot(slot).copy();
        try {
            p.setItemSlot(slot, new ItemStack(item));
            if (!worn.getAsBoolean()) bad.add(item.getDescription().getString() + " not seen as armour");
        } finally {
            p.setItemSlot(slot, old);
        }
    }
}
