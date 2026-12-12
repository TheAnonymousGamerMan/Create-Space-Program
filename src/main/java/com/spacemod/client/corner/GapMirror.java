package com.spacemod.client.corner;

import com.spacemod.planet.CornerFan;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Rotation;

import javax.annotation.Nullable;

/**
 * Real neighbours for chunk meshing next to the glued edges of a corner fan.
 *
 * The client's copy of the face-less (gap) quadrant holds duplicated land split along the
 * divider, which is often not the land that really lies across the glued edge. Mesh building
 * looks at neighbouring blocks to decide which faces to draw and how to light them, so blocks
 * along the glued edges lost faces (holes) or were lit wrongly (black). For meshing, a gap
 * position within 45 degrees of one of the gap's edge rays is answered with the real land across
 * that edge: the quadrant on the gap's other side, turned 90 degrees about the corner.
 */
public final class GapMirror {
    private GapMirror() {}

    /** Where a gap block's real content is, and how to turn its state into the gap's frame. */
    public record Hit(BlockPos source, Rotation rotation) {}

    @Nullable
    public static Hit map(BlockPos pos) {
        CornerFan.View v = CornerRender.active ? CornerRender.view : null;
        if (v == null) return null;
        int gx = v.gapX(), gz = v.gapZ();
        // Block centres are half-integral. Reject ordinary mesh lookups before
        // computing a rotation, including blocks just outside either gap edge.
        long ax = Math.round(v.apexX());
        long dx = pos.getX() - ax;
        if ((dx >= 0) != (gx > 0)) return null;
        long az = Math.round(v.apexZ());
        long dz = pos.getZ() - az;
        if ((dz >= 0) != (gz > 0)) return null;
        // turn by 90 degrees towards the far ray: from near the x-ray, (gx,0) -> (0,gz); from near the z-ray, the reverse
        boolean nearX = (dz >= 0 ? dz : ~dz) < (dx >= 0 ? dx : ~dx);
        boolean ccw = nearX == (gx == gz); // (x,z) -> (-z,x) maps (g,0) -> (0,g)
        // Reflecting the centre of block i maps it to block -i-1.
        long rx = ccw ? -dz - 1 : dz, rz = ccw ? dx : -dx - 1;
        BlockPos src = new BlockPos((int) (ax + rx), pos.getY(), (int) (az + rz));
        // content moves from src to pos by the inverse turn; (x,z) -> (-z,x) is Minecraft's CLOCKWISE_90
        Rotation toGap = ccw ? Rotation.COUNTERCLOCKWISE_90 : Rotation.CLOCKWISE_90;
        return new Hit(src, toGap);
    }
}
