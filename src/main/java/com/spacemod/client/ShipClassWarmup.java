package com.spacemod.client;

import com.spacemod.SpaceMod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

/** Pay Sable class transformation and verification costs during client loading.
 * Ship instances, world state and graphics buffers still belong to Sable's packet handler. */
public final class ShipClassWarmup {
    private ShipClassWarmup() {}

    private static final String[] SHIP = {
            "sublevel.ClientSubLevel",
            "sublevel.plot.ClientLevelPlot",
            "sublevel.plot.EmbeddedPlotLevelAccessor",
            "network.client.SubLevelSnapshotInterpolator"
    };
    private static final String[] RENDER = {
            "sublevel.render.vanilla.VanillaChunkedSubLevelRenderData",
            "sublevel.render.vanilla.VanillaSingleSubLevelRenderData",
            "sublevel.render.fancy.FancySubLevelRenderData"
    };

    static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            long start = System.nanoTime();
            int ships = load(SHIP);
            long middle = System.nanoTime();
            int renderers = load(RENDER);
            long end = System.nanoTime();
            SpaceMod.LOGGER.info("[tracking] Preloaded {} ship classes in {} ms and {} render classes in {} ms",
                    ships, (middle - start) / 1_000_000, renderers, (end - middle) / 1_000_000);
        });
    }

    private static int load(String[] names) {
        int loaded = 0;
        for (String name : names) {
            try {
                Class.forName("dev.ryanhcode.sable." + name, true, ShipClassWarmup.class.getClassLoader());
                loaded++;
            } catch (ClassNotFoundException e) {
                // Internal names vary between Sable versions. Missing classes can be left to Sable.
                SpaceMod.LOGGER.debug("[tracking] Skipping unavailable Sable class {}", name);
            }
        }
        return loaded;
    }
}
