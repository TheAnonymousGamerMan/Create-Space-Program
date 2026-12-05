package com.spacemod.client;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/** The client's current dimension (null before a world is loaded). */
public final class ClientDim {
    private ClientDim() {}

    public static ResourceKey<Level> get() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? null : mc.level.dimension();
    }
}
