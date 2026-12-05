package com.spacemod.client;

import com.spacemod.SpaceMod;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * "Planet size" on the Create World screen. Each size is a world type (spacemod:planet_N), so
 * this button just picks among those; it and the vanilla World Type button stay in step.
 */
public final class PlanetSizeButton {
    private PlanetSizeButton() {}

    private static final String PREFIX = "planet_";

    /** Circumference of a world type, 16384 for Default, or 0 if it isn't a planet. */
    static int size(WorldCreationUiState.WorldTypeEntry entry) {
        if (entry == null || entry.preset() == null) return 0;
        ResourceLocation id = entry.preset().unwrapKey().map(k -> k.location()).orElse(null);
        if (id == null) return 0;
        if (id.getNamespace().equals("minecraft") && id.getPath().equals("normal")) return 16384;
        if (!id.getNamespace().equals(SpaceMod.MODID) || !id.getPath().startsWith(PREFIX)) return 0;
        try {
            return Integer.parseInt(id.getPath().substring(PREFIX.length()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Component describe(WorldCreationUiState.WorldTypeEntry entry) {
        int c = size(entry);
        if (c <= 0) return Component.translatable("spacemod.createWorld.planetSize.off");
        return Component.translatable("spacemod.createWorld.planetSize.value",
                String.format("%,d", c), String.format("%,d", Math.round(c / (2 * Math.PI))));
    }

    public static void addTo(GridLayout layout, WorldCreationUiState state) {
        List<WorldCreationUiState.WorldTypeEntry> sizes = new ArrayList<>();
        for (WorldCreationUiState.WorldTypeEntry e : state.getNormalPresetList()) {
            int c = size(e);
            if (c > 0 && e.preset().unwrapKey().map(k -> k.location().getNamespace().equals(SpaceMod.MODID)).orElse(false)) {
                sizes.add(e);
            }
        }
        if (sizes.isEmpty()) return;
        sizes.sort((a, b) -> Integer.compare(size(a), size(b)));

        CycleButton<WorldCreationUiState.WorldTypeEntry> button = CycleButton
                .builder(PlanetSizeButton::describe)
                .withValues(sizes)
                .displayOnlyValue()
                .withInitialValue(state.getWorldType())
                .create(0, 0, 310, 20, Component.translatable("spacemod.createWorld.planetSize"),
                        (b, value) -> state.setWorldType(value));
        button.setTooltip(Tooltip.create(Component.translatable("spacemod.createWorld.planetSize.tooltip")));
        state.addListener(s -> {
            button.setValue(s.getWorldType());
            button.active = !s.isDebug();
        });
        layout.addChild(button, nextRow(layout), 0, 1, 2);
    }

    /** The first free row of the tab's grid (vanilla's World tab uses 3; read it to be safe). */
    private static int nextRow(GridLayout layout) {
        try {
            Field f = GridLayout.class.getDeclaredField("cellInhabitants");
            f.setAccessible(true);
            int rows = 0;
            for (Object cell : (List<?>) f.get(layout)) {
                Field r = cell.getClass().getDeclaredField("row");
                Field n = cell.getClass().getDeclaredField("occupiedRows");
                r.setAccessible(true);
                n.setAccessible(true);
                rows = Math.max(rows, r.getInt(cell) + n.getInt(cell));
            }
            return rows;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return 3;
        }
    }
}
