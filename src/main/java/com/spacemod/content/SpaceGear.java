package com.spacemod.content;

import com.spacemod.SpaceMod;
import com.spacemod.flight.Flight;
import com.spacemod.flight.FlightConfig;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.registries.DeferredItem;

import top.theillusivec4.curios.api.CuriosApi;

import java.util.EnumMap;
import java.util.List;

/**
 * Space gear (Dec 11): the Space Suit, the EVA Jetpack, and wearing things in Curios slots.
 * <ul>
 * <li>Space Suit: one item, worn as a chestplate or in the Curios body slot. In vacuum (see
 * {@link #breathable}) a player without one takes vacuumDamage a second (vacuumNeedsSuit, server
 * config); there is no oxygen to run out of (user's choice).</li>
 * <li>EVA Jetpack: worn in the Curios back slot. Floating free in vacuum you can only move with it
 * (W/A/S/D, jump up, sneak down, as before); without it you drift (client/space/VacuumClient). It never
 * runs out (user's choice).</li>
 * <li>Gravity Boots (GravityBoots) also count in the Curios feet slot, which this mod adds.</li>
 * </ul>
 * Curios slots for players: data/spacemod/curios/entities/spacemod.json; what goes where: the item
 * tags curios:body / back / feet.
 */
public final class SpaceGear {
    private SpaceGear() {}

    public static final Holder<ArmorMaterial> SUIT_MATERIAL = GravityBoots.MATERIALS.register("space_suit", () -> {
        EnumMap<ArmorItem.Type, Integer> def = new EnumMap<>(ArmorItem.Type.class);
        def.put(ArmorItem.Type.BOOTS, 0);
        def.put(ArmorItem.Type.LEGGINGS, 0);
        def.put(ArmorItem.Type.CHESTPLATE, 3);
        def.put(ArmorItem.Type.HELMET, 0);
        def.put(ArmorItem.Type.BODY, 0);
        return new ArmorMaterial(def, 10, SoundEvents.ARMOR_EQUIP_LEATHER, () -> Ingredient.of(Items.WHITE_WOOL),
                List.of(new ArmorMaterial.Layer(SpaceMod.id("space_suit"))), 0.0F, 0.0F);
    });

    public static final DeferredItem<ArmorItem> SPACE_SUIT = SpaceBlocks.ITEMS.register("space_suit",
            () -> new ArmorItem(SUIT_MATERIAL, ArmorItem.Type.CHESTPLATE, new Item.Properties().durability(ArmorItem.Type.CHESTPLATE.getDurability(20))));

    public static final DeferredItem<Item> EVA_JETPACK = SpaceBlocks.ITEMS.register("eva_jetpack",
            () -> new Item(new Item.Properties().stacksTo(1)));

    public static final ResourceKey<DamageType> VACUUM = ResourceKey.create(Registries.DAMAGE_TYPE, SpaceMod.id("vacuum"));

    /** Whether the entity wears this item: in an armour slot, or in any Curios slot. */
    public static boolean wearing(LivingEntity e, Item item) {
        for (EquipmentSlot s : EquipmentSlot.values())
            if (s.isArmor() && e.getItemBySlot(s).is(item)) return true;
        // Curios caches isEquipped(Item) for the entire tick, even across equipment changes.
        // The predicate overload reads active, non-cosmetic slots on every call.
        return CuriosApi.getCuriosInventory(e)
                .map(inv -> inv.isEquipped(stack -> stack.is(item)))
                .orElse(false);
    }

    public static boolean wearingSuit(LivingEntity e) {
        return wearing(e, SPACE_SUIT.get());
    }

    public static boolean wearingJetpack(LivingEntity e) {
        return wearing(e, EVA_JETPACK.get());
    }

    /**
     * Air you can breathe at height y: below the air's ceiling on the Overworld and the Nether, and
     * anywhere in a dimension that isn't one of our worlds (the End, other mods'). Not in the space
     * dimension, nor on any other world: the Moon and the small moons have no air, and Mars's and
     * Titan's air is for drag, not breathing.
     */
    public static boolean breathable(Level level, double y) {
        if (com.spacemod.space.SpaceBubbles.isSpace(level)) return false;
        Planet p = Planets.get(level.dimension());
        if (p == null) return true;
        if (!"Overworld".equals(p.name()) && !"Nether".equals(p.name())) return false;
        return Planets.round(level.dimension()) == null || y <= Flight.atmosphereTop(level); // flat worlds: no ceiling
    }

    private static boolean needsSuit() {
        try { return FlightConfig.VACUUM_NEEDS_SUIT.get(); } catch (IllegalStateException notLoaded) { return false; }
    }

    /** Whether vacuum hurts this player where they are now (any game mode; the tick skips creative). */
    public static boolean exposed(LivingEntity e) {
        return needsSuit() && !breathable(e.level(), e.getEyeY()) && !wearingSuit(e);
    }

    /** Vacuum damage, once a second, to players without a suit where there is no air (not in creative or spectator). */
    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer p) || p.isCreative() || p.isSpectator() || !p.isAlive()) return;
        if (p.tickCount % 20 != 0 || !exposed(p)) return;
        p.hurt(p.damageSources().source(VACUUM), (float) (double) FlightConfig.VACUUM_DAMAGE.get());
    }
}
