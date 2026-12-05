package com.spacemod.planet;

import com.spacemod.space.SpaceBubbles;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockGrowFeatureEvent;
import net.neoforged.neoforge.event.level.block.CropGrowEvent;

/**
 * Per-planet rules for living things (Nov 29). In the space dimension (ships and stations in orbit)
 * nothing grows: crops and stems stay as they are, saplings and mushrooms don't become trees, and
 * bone meal does nothing. On the Moon plants grow as in the Nether (user, Nov 29: "saplings can
 * grow on the moon like in the nether"); the Overworld is unchanged.
 *
 * Mobs: the Moon's biomes (moon, moon_mare) have no spawn lists, so nothing spawns there naturally
 * already; spawn eggs and summons still work.
 */
public final class LifeRules {
    private LifeRules() {}

    /** True where plants can grow: everywhere but the space dimension. */
    public static boolean canGrow(LevelAccessor level) {
        return !(level instanceof Level l) || !SpaceBubbles.isSpace(l);
    }

    @SubscribeEvent
    public static void onCropGrow(CropGrowEvent.Pre event) {
        if (!canGrow(event.getLevel())) event.setResult(CropGrowEvent.Pre.Result.DO_NOT_GROW);
    }

    @SubscribeEvent
    public static void onTreeGrow(BlockGrowFeatureEvent event) {
        if (!canGrow(event.getLevel())) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onBonemeal(PlayerInteractEvent.RightClickBlock event) {
        if (!event.getItemStack().is(Items.BONE_MEAL) || canGrow(event.getLevel())) return;
        event.setCanceled(true);
        if (!event.getLevel().isClientSide) event.getEntity().displayClientMessage(Component.literal("Nothing grows in space"), true);
    }
}
