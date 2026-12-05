package com.spacemod.seam;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.RigidMap;
import net.minecraft.world.level.ChunkPos;

/**
 * One chunk of a player's view: client chunk {@code clientChunk} shows real (canonical) chunk
 * ({@code canonicalX}, {@code canonicalZ}) of {@code face}, through rigid map {@code clientToHome}.
 */
public record Cell(long clientChunk, int canonicalX, int canonicalZ, Face face, RigidMap clientToHome,
                   RigidMap homeToClient, int crossings) {

    public long canonicalChunk() {
        return ChunkPos.asLong(canonicalX, canonicalZ);
    }

    public int clientChunkX() {
        return ChunkPos.getX(clientChunk);
    }

    public int clientChunkZ() {
        return ChunkPos.getZ(clientChunk);
    }

    /** Quarter turns from the real frame to the client frame (0..3). */
    public int toClientTurns() {
        return homeToClient.r;
    }

    public boolean isIdentity() {
        return clientToHome.r == 0 && ChunkPos.getX(clientChunk) == canonicalX && ChunkPos.getZ(clientChunk) == canonicalZ;
    }

    /** Real block -> client block X/Z. */
    public int clientBlockX(Atlas atlas, int x, int z) {
        int hx = (int) Math.floor(atlas.toHomeX(face, x + 0.5));
        return homeToClient.blockX(hx, z);
    }

    public int clientBlockZ(Atlas atlas, int x, int z) {
        int hx = (int) Math.floor(atlas.toHomeX(face, x + 0.5));
        return homeToClient.blockZ(hx, z);
    }

    /** Real point -> client point. */
    public double clientX(Atlas atlas, double x, double z) {
        return homeToClient.x(atlas.toHomeX(face, x), z);
    }

    public double clientZ(Atlas atlas, double x, double z) {
        return homeToClient.z(atlas.toHomeX(face, x), z);
    }
}
