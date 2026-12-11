package com.spacemod.content;

import com.spacemod.SpaceMod;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

import java.util.EnumMap;
import java.util.List;

/**
 * Gravity boots (Dec 8, user: "add gravity boots that make the planets gravity like the
 * Overworld"): worn on the feet, you walk, jump and fall as on the Overworld on any planet or moon
 * (PlanetGravity on arrival, OrbitalGravity every tick near the ground). They don't pull you down in
 * orbit or in space: high up, the orbital free fall still takes over as before, so a spacewalk still
 * floats. Ships are not affected (their gravity is Sable's, per dimension). Iron-boot armour.
 */
public final class GravityBoots {
    private GravityBoots() {}

    public static final DeferredRegister<ArmorMaterial> MATERIALS = DeferredRegister.create(Registries.ARMOR_MATERIAL, SpaceMod.MODID);

    public static final Holder<ArmorMaterial> MATERIAL = MATERIALS.register("gravity", () -> {
        EnumMap<ArmorItem.Type, Integer> def = new EnumMap<>(ArmorItem.Type.class);
        def.put(ArmorItem.Type.BOOTS, 2);
        def.put(ArmorItem.Type.LEGGINGS, 0);
        def.put(ArmorItem.Type.CHESTPLATE, 0);
        def.put(ArmorItem.Type.HELMET, 0);
        def.put(ArmorItem.Type.BODY, 0);
        return new ArmorMaterial(def, 9, SoundEvents.ARMOR_EQUIP_IRON, () -> Ingredient.of(Items.IRON_INGOT),
                List.of(new ArmorMaterial.Layer(SpaceMod.id("gravity"))), 0.0F, 0.1F);
    });

    public static final DeferredItem<ArmorItem> ITEM = SpaceBlocks.ITEMS.register("gravity_boots",
            () -> new ArmorItem(MATERIAL, ArmorItem.Type.BOOTS, new Item.Properties().durability(ArmorItem.Type.BOOTS.getDurability(25))));

    /** Whether an entity wears gravity boots: on its feet, or in a Curios slot (the feet slot, Dec 11). */
    public static boolean wearing(LivingEntity e) {
        return SpaceGear.wearing(e, ITEM.get());
    }

    /**
     * The gravity scale (x the Overworld's) an entity should have standing on a world whose own scale
     * is planetScale: the Overworld's (1) with the boots on, else the world's.
     */
    public static double surfaceScale(LivingEntity e, double planetScale) {
        return surfaceScale(wearing(e), planetScale);
    }

    public static double surfaceScale(boolean boots, double planetScale) {
        return boots ? 1.0 : planetScale;
    }
}
