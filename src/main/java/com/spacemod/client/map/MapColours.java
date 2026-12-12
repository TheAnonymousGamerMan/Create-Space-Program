package com.spacemod.client.map;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;

/** Vanilla-map-style colours for one column of the client's world. */
public final class MapColours {
    private MapColours() {}

    public static final int UNLOADED = 0;          // fully transparent: nothing known
    public static final int VOID = 0xFF000000;     // loaded but empty

    /** Columns whose chunk had no surface height (diagnostic, see MapRecorder's log line). */
    public static long missingHeights;
    /** Columns whose surface height was above the world (diagnostic). */
    public static long badHeights;

    /**
     * Colour (ABGR, as NativeImage stores it) of the client column (x, z), shaded by the slope
     * toward (x + northX, z + northZ) (one step "north" in whatever frame the map is drawn in),
     * or {@link #UNLOADED} if that chunk isn't loaded.
     */
    /**
     * True if the client really holds this chunk. Near the edge of the view, the client can
     * answer "has chunk" while handing out its empty stand-in chunk; those count as not loaded.
     */
    public static boolean loaded(ClientLevel level, int cx, int cz) {
        return level.hasChunk(cx, cz) && !(level.getChunk(cx, cz) instanceof net.minecraft.world.level.chunk.EmptyLevelChunk);
    }

    public static int column(ClientLevel level, BlockPos.MutableBlockPos pos, int x, int z, int northX, int northZ) {
        // Resolve the column's chunk once, including all underwater samples.
        int cx = x >> 4, cz = z >> 4;
        if (!level.hasChunk(cx, cz)) return UNLOADED;
        var chunk = level.getChunk(cx, cz);
        if (chunk instanceof net.minecraft.world.level.chunk.EmptyLevelChunk) return UNLOADED;
        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        int scan = 64;
        if (top >= level.getMaxBuildHeight()) { // a height above the world: start at the top and look down
            top = level.getMaxBuildHeight() - 1;
            scan = top - level.getMinBuildHeight();
            badHeights++;
        }
        if (top < level.getMinBuildHeight()) {
            // no height recorded for this column: start from the highest section that has blocks
            int section = chunk.getHighestFilledSectionIndex();
            if (section < 0) return VOID;
            top = net.minecraft.core.SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(section)) + 15;
            scan = top - level.getMinBuildHeight();
            missingHeights++;
        }
        pos.set(x, top, z);
        BlockState state = chunk.getBlockState(pos);
        MapColor colour = state.getMapColor(level, pos);
        // glass, barriers, or air under an out-of-date height: look a little further down
        for (int i = 0; colour == MapColor.NONE && i < scan && top > level.getMinBuildHeight(); i++) {
            pos.set(x, --top, z);
            state = chunk.getBlockState(pos);
            colour = state.getMapColor(level, pos);
        }
        if (colour == MapColor.NONE) return VOID;
        MapColor.Brightness b;
        if (state.getFluidState().is(FluidTags.WATER)) { // darker with depth, like vanilla maps
            int depth = 0;
            // The darkest shading starts at seven water blocks.
            while (depth < 7 && top - depth > level.getMinBuildHeight() && chunk.getBlockState(pos.set(x, top - depth - 1, z)).getFluidState().is(FluidTags.WATER)) depth++;
            b = depth < 3 ? MapColor.Brightness.HIGH : depth < 7 ? MapColor.Brightness.NORMAL : MapColor.Brightness.LOW;
        } else {
            int nx = x + northX, nz = z + northZ;
            int north = (nx >> 4) == cx && (nz >> 4) == cz
                    ? chunk.getHeight(Heightmap.Types.WORLD_SURFACE, nx, nz)
                    : loaded(level, nx >> 4, nz >> 4) ? level.getHeight(Heightmap.Types.WORLD_SURFACE, nx, nz) - 1 : top;
            b = top > north ? MapColor.Brightness.HIGH : top < north ? MapColor.Brightness.LOW : MapColor.Brightness.NORMAL;
        }
        return colour.calculateRGBColor(b);
    }
}
