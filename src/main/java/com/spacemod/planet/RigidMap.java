package com.spacemod.planet;

/**
 * A rigid move of the horizontal plane: a turn of {@code r} quarter turns followed by a shift.
 * Quarter turns go from +X toward +Z (east -> south), which is Minecraft's CLOCKWISE_90 seen
 * from above, and adds 90 degrees to yaw.
 *
 * Every crossing between two cube faces is one of these with whole-block shifts, so block
 * centres map to block centres and chunks map to whole chunks.
 */
public final class RigidMap {
    public static final RigidMap IDENTITY = new RigidMap(0, 0, 0);

    /** Quarter turns, 0..3. */
    public final int r;
    public final long tx, tz;

    public RigidMap(int r, long tx, long tz) {
        this.r = ((r % 4) + 4) % 4;
        this.tx = tx;
        this.tz = tz;
    }

    public static RigidMap translation(long tx, long tz) {
        return new RigidMap(0, tx, tz);
    }

    public double x(double x, double z) {
        return switch (r) {
            case 0 -> x;
            case 1 -> -z;
            case 2 -> -x;
            default -> z;
        } + tx;
    }

    public double z(double x, double z) {
        return switch (r) {
            case 0 -> z;
            case 1 -> x;
            case 2 -> -z;
            default -> -x;
        } + tz;
    }

    /** Rotates a direction / velocity (no shift). */
    public double dx(double x, double z) {
        return switch (r) { case 0 -> x; case 1 -> -z; case 2 -> -x; default -> z; };
    }

    public double dz(double x, double z) {
        return switch (r) { case 0 -> z; case 1 -> x; case 2 -> -z; default -> -x; };
    }

    /** Block (integer cell) -> block. */
    public int blockX(int x, int z) {
        return (int) Math.floor(x(x + 0.5, z + 0.5));
    }

    public int blockZ(int x, int z) {
        return (int) Math.floor(z(x + 0.5, z + 0.5));
    }

    /** Chunk -> chunk. */
    public int chunkX(int cx, int cz) {
        return Math.floorDiv((int) Math.floor(x(cx * 16 + 8, cz * 16 + 8)), 16);
    }

    public int chunkZ(int cx, int cz) {
        return Math.floorDiv((int) Math.floor(z(cx * 16 + 8, cz * 16 + 8)), 16);
    }

    public float yaw(float yaw) {
        return yaw + 90.0F * r;
    }

    /** this after other: p -> this(other(p)). */
    public RigidMap after(RigidMap other) {
        long nx = Math.round(dx(other.tx, other.tz)) + tx;
        long nz = Math.round(dz(other.tx, other.tz)) + tz;
        return new RigidMap(r + other.r, nx, nz);
    }

    public RigidMap inverse() {
        RigidMap rot = new RigidMap(-r, 0, 0);
        return new RigidMap(-r, -Math.round(rot.dx(tx, tz)), -Math.round(rot.dz(tx, tz)));
    }

    public boolean isIdentity() {
        return r == 0 && tx == 0 && tz == 0;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof RigidMap m && m.r == r && m.tx == tx && m.tz == tz;
    }

    @Override
    public int hashCode() {
        return (int) (r * 31 + tx * 961 + tz * 29791);
    }

    @Override
    public String toString() {
        return "RigidMap[r=" + r + ", t=(" + tx + "," + tz + ")]";
    }
}
