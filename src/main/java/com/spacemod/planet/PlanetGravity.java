package com.spacemod.planet;

import com.spacemod.SpaceMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

/**
 * Applies per-planet gravity to players and mobs.
 *
 * Sable's data/<ns>/dimension_physics/*.json controls gravity for physics
 * structures (Aeronautics ships). It does NOT touch normal entities, so we
 * scale the vanilla gravity attribute to match.
 */
public final class PlanetGravity {
    private PlanetGravity() {}

    private static final ResourceLocation MODIFIER_ID = SpaceMod.id("planet_gravity");

    /** Fires when an entity spawns, loads, or changes dimension. */
    @SubscribeEvent
    public static void onJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof LivingEntity living)) return;

        Planet planet = Planets.get(event.getLevel().dimension());
        double scale = planet == null ? 1.0 : com.spacemod.content.GravityBoots.surfaceScale(living, planet.gravity()); // boots (Dec 8)
        // space: no uniform gravity (the bubbles add the tidal part for mobs and items)
        if (event.getLevel().dimension() == com.spacemod.space.SpaceBubbles.SPACE) scale = 0.0;

        AttributeInstance gravity = living.getAttribute(Attributes.GRAVITY);
        if (gravity != null) {
            gravity.removeModifier(MODIFIER_ID);
            if (scale != 1.0) {
                // ADD_MULTIPLIED_TOTAL: final = base * (1 + amount)  ->  amount = scale - 1
                gravity.addTransientModifier(new AttributeModifier(
                        MODIFIER_ID, scale - 1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            }
        }

        AttributeInstance safeFall = living.getAttribute(Attributes.SAFE_FALL_DISTANCE);
        if (safeFall != null) {
            safeFall.removeModifier(MODIFIER_ID);
            if (scale < 1.0 && scale > 0.0) {
                // Falls hurt less in low gravity: scale safe distance inversely
                safeFall.addTransientModifier(new AttributeModifier(
                        MODIFIER_ID, 1.0 / scale - 1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            }
        }
    }
}
