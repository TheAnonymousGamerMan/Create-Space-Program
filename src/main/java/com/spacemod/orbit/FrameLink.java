package com.spacemod.orbit;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.Frames;
import com.spacemod.planet.RigidMap;

/**
 * Links a body's frame (the flat-world coordinates it actually has, which past a turned edge or
 * the seam belong to the face it came from) with canonical face coordinates.
 */
public final class FrameLink {
    private FrameLink() {}

    /** Frame to canonical map for a body at frame (x, z) that belongs to {@code home} (null = nearest-face rule). */
    public static RigidMap toCanonical(Atlas a, Face home, double x, double z) {
        double half = a.circumference() / 2.0;
        if (x >= -half && x < half && a.sphere().faceAt(x, z) != null) return RigidMap.IDENTITY;
        if (home != null) return Frames.resolveFrom(a, home, x, z).map();
        RigidMap m = Frames.toReal(a, x, z, null);
        return m == null ? RigidMap.IDENTITY : m;
    }

    /**
     * Map from face {@code f}'s canonical coordinates to the body's frame, valid around the body
     * (frame position (fx, fz), frame-to-canonical {@code toCanon}): the copy of that face drawn
     * next to the body.
     */
    public static RigidMap faceToFrame(Atlas a, RigidMap toCanon, double fx, double fz, Face f) {
        double cx = toCanon.x(fx, fz), cz = toCanon.z(fx, fz);
        // a point on f itself, as near the body as possible (realToClient needs a real point)
        double s = a.size();
        double hx = a.toHomeX(f, cx);
        double x0 = a.x0(f), z0 = a.z0(f);
        double px = Math.max(x0 + 0.5, Math.min(x0 + s - 0.5, hx));
        double pz = Math.max(z0 + 0.5, Math.min(z0 + s - 0.5, cz));
        double tx = a.toCanonicalX(px);
        Chart chart = Chart.at(a, cx, cz);
        RigidMap c = Frames.realToClient(chart, tx, pz, cx, cz);
        if (c == null) c = RigidMap.IDENTITY; // not drawn near here (should not happen): best effort
        return toCanon.inverse().after(c);
    }
}
