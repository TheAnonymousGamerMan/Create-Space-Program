package com.spacemod.planet;

/**
 * A planet's land heights on a cube-sphere grid (the globe survey: res x res per face, GlobeSurvey
 * / GlobeNet.FaceData), for shading its relief on the maps (Dec 6: "just like when you are in real
 * orbit you can see ridges"). height() samples it (bilinear, the sea as flat at sea level);
 * shade() lights the slopes there from a direction, the slopes exaggerated so ridges show from
 * far out. Faces not received yet shade nothing (1). Pure maths.
 */
public final class ReliefGrid {
    public final int res, seaLevel;
    private final short[][] heights; // per face, [j * res + i]; null until received

    public ReliefGrid(int res, int seaLevel) {
        this.res = res;
        this.seaLevel = seaLevel;
        this.heights = new short[6][];
    }

    public void put(int face, short[] h) {
        if (face >= 0 && face < 6 && h != null && h.length == res * res) heights[face] = h;
    }

    public boolean complete() {
        for (short[] h : heights) if (h == null) return false;
        return true;
    }

    /** Land height (absolute Y, the sea flat at sea level) at a unit-sphere point, or NaN if that face isn't here yet. */
    public double height(CubeSphere.V3 p) {
        CubeSphere.Face f = faceOf(p);
        short[] h = heights[f.ordinal()];
        if (h == null) return Double.NaN;
        double dn = p.dot(f.n);
        double u = Math.atan(p.dot(f.t1) / dn) * 4.0 / Math.PI, v = Math.atan(p.dot(f.t2) / dn) * 4.0 / Math.PI;
        // texel (i, j) is at home x0 + (i + 0.5) S / res, z0 + (j + 0.5) S / res (GlobeNet.FaceData)
        double fi = (u + 1) * 0.5 * res - 0.5, fj = (1 - v) * 0.5 * res - 0.5;
        fi = Math.max(0, Math.min(res - 1.0001, fi));
        fj = Math.max(0, Math.min(res - 1.0001, fj));
        int i = (int) fi, j = (int) fj;
        double a = fi - i, b = fj - j;
        double h00 = land(h[j * res + i]), h10 = land(h[j * res + i + 1]);
        double h01 = land(h[(j + 1) * res + i]), h11 = land(h[(j + 1) * res + i + 1]);
        return (h00 * (1 - a) + h10 * a) * (1 - b) + (h01 * (1 - a) + h11 * a) * b;
    }

    private double land(short y) {
        return Math.max(y, seaLevel);
    }

    /**
     * Brightness factor for the relief at a unit-sphere point lit from the unit direction light:
     * the slope there (from the heights one texel either side, steepened by exaggeration) against
     * the smooth sphere's, 0.75 (a slope facing away) to 1.25 (facing the light); 1 on flat
     * ground or where there is no data.
     */
    public double shade(CubeSphere.V3 p, CubeSphere.V3 light, double radius, double exaggeration) {
        CubeSphere.V3 t1 = Math.abs(p.y()) < 0.9 ? p.cross(new CubeSphere.V3(0, 1, 0)).normalize() : p.cross(new CubeSphere.V3(1, 0, 0)).normalize();
        CubeSphere.V3 t2 = p.cross(t1);
        double d = (Math.PI / 2) / res; // about one texel, as an angle
        double ha = height(p.add(t1.scale(d)).normalize()), hb = height(p.add(t1.scale(-d)).normalize());
        double hc = height(p.add(t2.scale(d)).normalize()), hd = height(p.add(t2.scale(-d)).normalize());
        if (Double.isNaN(ha) || Double.isNaN(hb) || Double.isNaN(hc) || Double.isNaN(hd)) return 1.0;
        double gx = (ha - hb) / (2 * d * radius), gy = (hc - hd) / (2 * d * radius);
        CubeSphere.V3 n = p.add(t1.scale(-exaggeration * gx)).add(t2.scale(-exaggeration * gy)).normalize();
        double change = n.dot(light) - p.dot(light);
        return Math.max(0.75, Math.min(1.25, 1.0 + 0.9 * change)); // Dec 6: was 0.4..1.7 at 1.8, too strong
    }

    private static CubeSphere.Face faceOf(CubeSphere.V3 p) {
        CubeSphere.Face best = CubeSphere.Face.E0;
        double bd = -2;
        for (CubeSphere.Face f : CubeSphere.Face.values()) {
            double dd = p.dot(f.n);
            if (dd > bd) { bd = dd; best = f; }
        }
        return best;
    }
}
