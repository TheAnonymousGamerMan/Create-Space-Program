package com.spacemod.seam;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * A player's chunk view on a round planet, built from their {@link com.spacemod.planet.Chart}.
 *
 * Vanilla asks it about real (canonical) chunks: {@link #contains} is true for every real chunk
 * the player sees, wherever it appears on their screen. It also remembers which client chunk(s)
 * show each real chunk, which the packet rewriter uses. Near a cube corner one real chunk can be
 * on screen twice (see Chart); it is still one chunk, tracked and updated once.
 *
 * @param centerClient client chunk the player is in
 * @param cells        client chunk -> cell
 * @param byCanonical  real chunk -> cells showing it
 */
public record ChartTrackingView(long centerClient, int viewDistance, Long2ObjectMap<Cell> cells,
                                Long2ObjectMap<List<Cell>> byCanonical) implements ChunkTrackingView {

    public static ChartTrackingView of(long centerClient, int viewDistance, List<Cell> list) {
        Long2ObjectMap<Cell> cells = new Long2ObjectOpenHashMap<>(list.size());
        Long2ObjectMap<List<Cell>> by = new Long2ObjectOpenHashMap<>(list.size());
        for (Cell c : list) {
            cells.put(c.clientChunk(), c);
            by.computeIfAbsent(c.canonicalChunk(), k -> new ArrayList<>(1)).add(c);
        }
        return new ChartTrackingView(centerClient, viewDistance, cells, by);
    }

    public List<Cell> cellsFor(long canonicalChunk) {
        List<Cell> l = byCanonical.get(canonicalChunk);
        return l == null ? Collections.emptyList() : l;
    }

    public List<Cell> cellsFor(int canonicalChunkX, int canonicalChunkZ) {
        return cellsFor(ChunkPos.asLong(canonicalChunkX, canonicalChunkZ));
    }

    @Override
    public boolean contains(int x, int z, boolean includeOuterChunksAdjacentToViewBorder) {
        return byCanonical.containsKey(ChunkPos.asLong(x, z));
    }

    @Override
    public void forEach(Consumer<ChunkPos> action) {
        for (long k : byCanonical.keySet()) action.accept(new ChunkPos(k));
    }

    @Override
    public boolean equals(Object o) {
        return this == o;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }
}
