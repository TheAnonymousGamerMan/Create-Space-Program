package com.spacemod.client.corner;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.function.Predicate;

/** Per-renderer scratch list. Preserve vanilla's order, including reverse translucent draws. */
public final class TerrainSections<T> {
    private final ObjectArrayList<T> drawable = new ObjectArrayList<>();
    private ObjectArrayList<T> source;
    private int size;

    public boolean matches(ObjectArrayList<T> visible) {
        return source == visible && size == visible.size();
    }

    public void collect(ObjectArrayList<T> visible, Predicate<T> hasLayers) {
        clear();
        for (int i = 0; i < visible.size(); i++) {
            T section = visible.get(i);
            if (hasLayers.test(section)) drawable.add(section);
        }
        source = visible;
        size = visible.size();
    }

    public ObjectArrayList<T> drawList() {
        return drawable;
    }

    public void clear() {
        source = null;
        drawable.clear();
    }
}
