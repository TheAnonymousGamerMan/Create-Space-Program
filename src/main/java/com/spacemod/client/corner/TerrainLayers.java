package com.spacemod.client.corner;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;
import java.util.function.Function;

/** Preserve visible order while grouping the four forward terrain passes. */
public final class TerrainLayers<T> {
    public interface Mesh {
        int spacemod$layerMask();
    }

    private final ObjectArrayList<T> all = new ObjectArrayList<>();
    private final ObjectArrayList<T> solid = new ObjectArrayList<>();
    private final ObjectArrayList<T> mipped = new ObjectArrayList<>();
    private final ObjectArrayList<T> cutout = new ObjectArrayList<>();
    private final ObjectArrayList<T> tripwire = new ObjectArrayList<>();
    private ObjectArrayList<T> source;
    private int size;

    public boolean matches(ObjectArrayList<T> visible) {
        return source == visible && size == visible.size();
    }

    public void collect(ObjectArrayList<T> visible, Function<T, CompiledSection> compiled) {
        clear();
        for (int i = 0; i < visible.size(); i++) {
            T section = visible.get(i);
            CompiledSection mesh = compiled.apply(section);
            if (mesh.hasNoRenderableLayers()) continue;
            all.add(section);
            // Custom meshes may change their layers in place. Keep vanilla's
            // per-draw check for them instead of caching their layer membership.
            int mask = mesh.getClass() == CompiledSection.class && mesh instanceof Mesh cached
                    ? cached.spacemod$layerMask() : 15;
            if ((mask & 1) != 0) solid.add(section);
            if ((mask & 2) != 0) mipped.add(section);
            if ((mask & 4) != 0) cutout.add(section);
            if ((mask & 8) != 0) tripwire.add(section);
        }
        source = visible;
        size = visible.size();
    }

    public ObjectArrayList<T> forLayer(RenderType layer) {
        if (layer == RenderType.solid()) return solid;
        if (layer == RenderType.cutoutMipped()) return mipped;
        if (layer == RenderType.cutout()) return cutout;
        if (layer == RenderType.tripwire()) return tripwire;
        // Translucent rendering also uses this list for resorting and cancelling old tasks.
        return all;
    }

    public int drawable() { return all.size(); }
    public int forwardEntries() { return solid.size() + mipped.size() + cutout.size() + tripwire.size(); }

    public void clear() {
        source = null;
        all.clear();
        solid.clear();
        mipped.clear();
        cutout.clear();
        tripwire.clear();
    }
}
