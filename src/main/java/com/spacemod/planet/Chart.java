package com.spacemod.planet;

import com.spacemod.planet.Atlas.Side;
import com.spacemod.planet.CubeSphere.Face;

/**
 * One player's flat view of the cube sphere.
 *
 * The client draws an ordinary flat grid. The chart says which real chunk (and which rotation)
 * every client chunk shows. It is anchored on a <b>home face</b> with a rigid map {@code toClient}
 * from that face's home coordinates to client coordinates; every other client position is
 * reached by walking across face edges with the exact rigid edge maps from {@link Atlas}.
 *
 * <h2>Corners</h2>
 * Three faces meet at a cube corner, so they only add up to 270 degrees, but the client grid
 * has 360. Around each corner one 90-degree quadrant of the client grid (the one beyond both
 * edges of the home face, i.e. behind the corner as seen from the player) has no "own" face.
 * It is filled by continuing the two neighbouring faces into it: the part nearer one
 * neighbour continues that neighbour, the part nearer the other continues the other. The two
 * continuations meet along the <b>divider</b>: the ray from the player through the corner,
 * carried on past it. So:
 *  - every face you can walk straight into, and both edges into that quadrant, are exactly right;
 *  - the one place where unrelated land meets (unavoidable: 90 degrees are missing) lies directly
 *    behind the corner, pointing straight away from the player, so it is seen end-on instead
 *    of as a wall;
 *  - the quadrant only shows real chunks a second time, never copies of blocks.
 * The divider's direction is measured in client coordinates and snapped to {@link #DIVIDER_STEP}
 * degrees with hysteresis, so it doesn't flicker, and so switching home face (which keeps client
 * coordinates) never changes what is drawn. As the player walks around a corner the divider
 * turns with them and only chunks the divider sweeps over are redrawn.
 */
public final class Chart {

    // At 32 chunks of view distance even a 128-block face can be crossed repeatedly.
    private static final int MAX_CROSSINGS = 12;

    /** A client chunk's real chunk: face, client->home map and how many edges were crossed. */
    public record Placement(Face face, RigidMap clientToHome, int crossings) {
        public boolean resolved() {
            return crossings <= MAX_CROSSINGS;
        }

        public RigidMap homeToClient() {
            return clientToHome.inverse();
        }
    }

    /** Maximum distance inside a new face before it becomes home. */
    public static final double HOME_HYSTERESIS = 4.0;
    /** The divider direction is snapped to multiples of this (degrees). */
    public static final double DIVIDER_STEP = 7.5;
    /** Extra angle (degrees) past a step boundary before the divider moves, at least... */
    public static final double DIVIDER_HYSTERESIS = 1.0;
    /** ...and at least this many blocks of sideways movement (matters close to the corner). */
    public static final double DIVIDER_HYSTERESIS_BLOCKS = 3.0;
    private static final int DIVIDER_STEPS = (int) Math.round(360.0 / DIVIDER_STEP);
    /** Beyond this distance from a corner no corner is active. */
    public static final double ACTIVE_CORNER_RANGE = 1024.0;

    private final Atlas atlas;
    private Face home;
    private RigidMap toClient;
    /** Active corner of the home face as signs (cornerX = -1 west / +1 east, cornerZ = -1 north / +1 south), or 0. */
    private int cornerX, cornerZ;
    /** Divider direction in client coordinates, in DIVIDER_STEP units (0 = +X, turning toward +Z), or -1. */
    private int divider = -1;

    public Chart(Atlas atlas, Face home, RigidMap toClient) {
        this.atlas = atlas;
        this.home = home;
        this.toClient = toClient;
    }

    /**
     * A copy of a chart as the server last described it (see TruePosition), for the client:
     * resolving client chunks with it gives the same answers as the server's chart.
     */
    public static Chart of(Atlas atlas, Face home, RigidMap toClient, int cornerX, int cornerZ, int divider) {
        Chart c = new Chart(atlas, home, toClient);
        c.cornerX = cornerX;
        c.cornerZ = cornerZ;
        c.divider = divider;
        return c;
    }

    /** A chart for a player standing at a canonical position, client coordinates = canonical. */
    public static Chart at(Atlas atlas, double x, double z) {
        Face f = atlas.sphere().faceOrExtension(x, z);
        double hx = atlas.toHomeX(f, x);
        Chart c = new Chart(atlas, f, RigidMap.translation(Math.round(x - hx), 0));
        c.update(x, z);
        return c;
    }

    public Atlas atlas() { return atlas; }
    public Face home() { return home; }
    public RigidMap toClient() { return toClient; }
    public int divider() { return divider; }

    /** The divider direction in client coordinates (degrees, 0 = +X, 90 = +Z), or NaN. */
    public double dividerDegrees() {
        return divider < 0 ? Double.NaN : divider * DIVIDER_STEP;
    }

    /** Anything that changes what is drawn. */
    public record Key(Face home, RigidMap toClient, int cornerX, int cornerZ, int divider) {}

    public Key key() {
        return new Key(home, toClient, cornerX, cornerZ, divider);
    }

    // ------------------------------------------------------------------ resolving

    /** Which real chunk a client chunk shows. */
    public Placement placeChunk(int cx, int cz) {
        return resolve(cx * 16 + 8, cz * 16 + 8);
    }

    /**
     * Which real place a client point is. Points are resolved through their chunk, so every
     * block of a client chunk belongs to the same real chunk (no chunk is ever split).
     */
    public Placement placePoint(double x, double z) {
        return placeChunk(Math.floorDiv((int) Math.floor(x), 16), Math.floorDiv((int) Math.floor(z), 16));
    }

    private Placement resolve(double clientX, double clientZ) {
        RigidMap fromClient = toClient.inverse();
        double x = fromClient.x(clientX, clientZ);
        double z = fromClient.z(clientX, clientZ);
        Face face = home;
        RigidMap acc = fromClient;
        for (int step = 0; step <= MAX_CROSSINGS; step++) {
            Side sx = atlas.overshoot(face, Side.EAST, x, z) > 0 ? Side.EAST
                    : atlas.overshoot(face, Side.WEST, x, z) > 0 ? Side.WEST : null;
            Side sz = atlas.overshoot(face, Side.NORTH, x, z) > 0 ? Side.NORTH
                    : atlas.overshoot(face, Side.SOUTH, x, z) > 0 ? Side.SOUTH : null;
            if (sx == null && sz == null) return new Placement(face, acc, step);
            Side cross;
            if (sx != null && sz != null) {
                boolean active = step == 0 && divider >= 0
                        && sx.dx == cornerX && sz.dz == cornerZ;
                Side bySide = active ? dividerSide(x, z, sx, sz, fromClient) : null;
                // Small planets can show both ends of the shared edge. Continue the
                // same neighbour at its far end even though only one corner is active.
                if (bySide == null && step == 0 && divider >= 0 && divider % (DIVIDER_STEPS / 4) == 0) {
                    boolean alongZ = ((divider / (DIVIDER_STEPS / 4) + toClient.r) & 1) != 0;
                    if (alongZ && sx.dx == cornerX) bySide = sx;
                    if (!alongZ && sz.dz == cornerZ) bySide = sz;
                }
                if (bySide != null) {
                    cross = bySide;
                } else {
                    double ox = atlas.overshoot(face, sx, x, z), oz = atlas.overshoot(face, sz, x, z);
                    cross = ox >= oz ? sx : sz; // dominant overshoot first, ties go east/west
                }
            } else {
                cross = sx != null ? sx : sz;
            }
            Atlas.Edge e = atlas.edge(face, cross);
            double nx = e.map().x(x, z), nz = e.map().z(x, z);
            x = nx;
            z = nz;
            acc = e.map().after(acc);
            face = e.to();
        }
        return new Placement(face, acc, MAX_CROSSINGS + 1);
    }

    /**
     * In the quadrant behind the active corner: which neighbour this home point continues, by
     * which side of the divider it is on (ties go east/west). Null if the divider is degenerate.
     */
    private Side dividerSide(double x, double z, Side sx, Side sz, RigidMap fromClient) {
        double a = Math.toRadians(divider * DIVIDER_STEP);
        double cdx = Math.cos(a), cdz = Math.sin(a);
        // divider direction in home coordinates, measured away from the corner into the quadrant
        double du = Math.max(0.0, fromClient.dx(cdx, cdz) * cornerX);
        double dv = Math.max(0.0, fromClient.dz(cdx, cdz) * cornerZ);
        if (du <= 1e-9 && dv <= 1e-9) return null;
        double u = (x - cornerHX()) * cornerX; // >= 0: past the north-south edge
        double v = (z - cornerHZ()) * cornerZ; // >= 0: past the east-west edge
        // near the v = 0 ray the land continues the neighbour across the north-south edge (sx)
        return v * du <= u * dv ? sx : sz;
    }

    /** Active corner of the home face, in client coordinates, or null if no corner is active. */
    public double[] cornerClient() {
        if (cornerX == 0 || cornerZ == 0) return null;
        double hx = cornerHX(), hz = cornerHZ();
        return new double[]{toClient.x(hx, hz), toClient.z(hx, hz)};
    }

    /**
     * The client quadrant at the active corner that has no face of its own (beyond both home
     * edges; the chart fills it with duplicated continuations split by the divider), as the signs
     * {x, z} of its client directions from the corner. Null if no corner is active.
     */
    public int[] gapClient() {
        if (cornerX == 0 || cornerZ == 0) return null;
        return new int[]{(int) Math.signum(toClient.dx(cornerX, cornerZ)), (int) Math.signum(toClient.dz(cornerX, cornerZ))};
    }

    private double cornerHX() {
        return cornerX < 0 ? atlas.x0(home) : atlas.x0(home) + atlas.size();
    }

    private double cornerHZ() {
        return cornerZ < 0 ? atlas.z0(home) : atlas.z0(home) + atlas.size();
    }

    /** Client point -> real canonical X/Z. */
    public double[] toCanonical(double clientX, double clientZ) {
        double[] h = toHome(placePoint(clientX, clientZ), clientX, clientZ);
        return new double[]{atlas.toCanonicalX(h[0]), h[1]};
    }

    /**
     * Client point -> home coordinates of its placement's face, kept inside the real chunk the
     * client chunk resolved to. (A point exactly on a chunk edge belongs to the chunk on its
     * low side; after a 90/180 degree turn that edge would be the far side of another chunk, so
     * it is nudged back in. Only exact-boundary points move, by less than 1e-6 of a block.)
     */
    public double[] toHome(Placement p, double clientX, double clientZ) {
        RigidMap m = p.clientToHome();
        int ccx = Math.floorDiv((int) Math.floor(clientX), 16), ccz = Math.floorDiv((int) Math.floor(clientZ), 16);
        double cx = m.x(ccx * 16 + 8, ccz * 16 + 8), cz = m.z(ccx * 16 + 8, ccz * 16 + 8);
        double minX = Math.floor(cx / 16) * 16, minZ = Math.floor(cz / 16) * 16;
        double x = clamp(m.x(clientX, clientZ), minX, minX + 16 - 1e-7);
        double z = clamp(m.z(clientX, clientZ), minZ, minZ + 16 - 1e-7);
        return new double[]{x, z};
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ------------------------------------------------------------------ following the player

    /**
     * Follows the player to client position (x, z): switches home face, active corner and divider
     * with hysteresis. Returns true if the key changed (caller should recompute its view).
     */
    public boolean update(double clientX, double clientZ) {
        Key before = key();

        // 1. Home face: switch once the player is clearly inside another face.
        Placement here = placePoint(clientX, clientZ);
        if (here.face() != home) {
            // Switch once the player is clearly outside the home face (hysteresis), measured from
            // the home face so that walking exactly along an edge past a corner still switches.
            // Standing in the quadrant behind a corner (reached through two edges) means the player
            // walked through the corner point itself: adopt that face at once.
            RigidMap fc = toClient.inverse();
            double px = fc.x(clientX, clientZ), pz = fc.z(clientX, clientZ);
            double outside = 0;
            for (Side sd : Side.values()) outside = Math.max(outside, atlas.overshoot(home, sd, px, pz));
            // Near a vertex, four blocks of overshoot can swing the divider by almost
            // a quarter turn. Switch while the divider is still in the shared edge's bin.
            double dx = Math.min(Math.abs(px - atlas.x0(home)), Math.abs(px - atlas.x0(home) - atlas.size()));
            double dz = Math.min(Math.abs(pz - atlas.z0(home)), Math.abs(pz - atlas.z0(home) - atlas.size()));
            double threshold = Math.min(HOME_HYSTERESIS, Math.max(dx, dz) * Math.tan(Math.toRadians(DIVIDER_STEP * 0.4)));
            if (here.crossings() >= 2 || outside >= threshold) {
                // keep the drawing identical: new home coordinates map to the same client spot
                RigidMap oldHomeToNew = here.clientToHome().after(toClient);
                toClient = toClient.after(oldHomeToNew.inverse());
                home = here.face();
                cornerX = cornerZ = 0; // recomputed below; the divider is in client coordinates and stays
            }
        }

        // 2. Active corner (the home face's corner in the player's quarter of the face) and divider.
        RigidMap fromClient = toClient.inverse();
        double hx = fromClient.x(clientX, clientZ), hz = fromClient.z(clientX, clientZ);
        int x0 = atlas.x0(home), z0 = atlas.z0(home), s = atlas.size();
        int ncx = hx < x0 + s / 2.0 ? -1 : 1;
        int ncz = hz < z0 + s / 2.0 ? -1 : 1;
        double cornerHX = ncx < 0 ? x0 : x0 + s;
        double cornerHZ = ncz < 0 ? z0 : z0 + s;
        if (Math.hypot(hx - cornerHX, hz - cornerHZ) > ACTIVE_CORNER_RANGE) {
            cornerX = cornerZ = 0;
            divider = -1;
        } else {
            boolean sameCorner = ncx == cornerX && ncz == cornerZ;
            cornerX = ncx;
            cornerZ = ncz;
            // direction from the player to the corner, in client coordinates
            double kx = toClient.x(cornerHX, cornerHZ) - clientX, kz = toClient.z(cornerHX, cornerHZ) - clientZ;
            double dist = Math.hypot(kx, kz);
            if (dist > 1e-6) {
                double angle = Math.toDegrees(Math.atan2(kz, kx));
                int nearest = Math.floorMod((int) Math.round(angle / DIVIDER_STEP), DIVIDER_STEPS);
                // A stale divider on the other side of an edge redraws an entire strip at rebase.
                boolean onEdge = nearest % (DIVIDER_STEPS / 4) == 0;
                if (divider < 0 || !sameCorner || onEdge) {
                    divider = nearest;
                } else {
                    double off = angle - divider * DIVIDER_STEP;
                    off -= 360.0 * Math.floor((off + 180.0) / 360.0);
                    double hysteresis = Math.max(DIVIDER_HYSTERESIS, Math.toDegrees(Math.atan2(DIVIDER_HYSTERESIS_BLOCKS, dist)));
                    if (Math.abs(off) > DIVIDER_STEP / 2.0 + hysteresis) divider = nearest;
                }
            }
        }
        return !before.equals(key());
    }
}
