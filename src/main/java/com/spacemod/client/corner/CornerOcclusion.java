package com.spacemod.client.corner;

import com.spacemod.planet.CornerFan;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;
import net.minecraft.core.Direction;

/** Conservative section connectivity for the three faces around a cube corner. */
public final class CornerOcclusion {
    private CornerOcclusion() {}

    private static final Direction[] FACES = Direction.values();
    private static boolean enabled = true;

    public static boolean enabled() { return enabled; }

    public static void setEnabled(boolean value) { enabled = value; }

    // Signed distances of section centres into the duplicate quadrant. Keep
    // a column on either side of each cut open so the fan can join both edges.
    public static boolean hidden(CornerFan.View view, int x, int z) {
        return (x + 8 - view.apexX()) * view.gapX() > 16
                && (z + 8 - view.apexZ()) * view.gapZ() > 16;
    }

    public static boolean protectedSection(CornerFan.View view, int x, int y, int z,
                                           int cameraX, int cameraY, int cameraZ) {
        if (Math.abs(x - cameraX) <= 16 && Math.abs(y - cameraY) <= 16 && Math.abs(z - cameraZ) <= 16)
            return true;
        double dx = (x + 8 - view.apexX()) * view.gapX();
        double dz = (z + 8 - view.apexZ()) * view.gapZ();
        return (Math.abs(dx) <= 16 && dz >= -16) || (Math.abs(dz) <= 16 && dx >= -16);
    }

    // A bent ray can enter from any side. Only reject an exit when no other
    // face connects to it. Unbuilt sections must remain reachable for meshing.
    public static boolean canExit(CompiledSection mesh, Direction exit) {
        if (mesh == CompiledSection.EMPTY || mesh == CompiledSection.UNCOMPILED) return true;
        if (mesh.facesCanSeeEachother(exit.getOpposite(), exit)) return true;
        for (Direction entry : FACES) {
            if (entry.getAxis() != exit.getAxis() && mesh.facesCanSeeEachother(entry, exit)) return true;
        }
        return false;
    }
}
