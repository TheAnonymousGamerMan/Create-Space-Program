package com.spacemod.orbit;

/**
 * One physics bubble in the shared space dimension: a free-falling, non-rotating local frame that
 * every ship in it shares (see claude/solar-system-design.md, "Frame management").
 *
 *   p_MC = slot + M (r - r_anchor(t))      v_MC = M (v - v_anchor(t))
 *
 * r, v are canonical heliocentric; M mirrors Z (the planet dimensions map onto their spheres
 * mirrored, so the same convention keeps handedness identical everywhere) and is never rotated.
 * Bubbles live in separate slots far apart, so they never share chunks, collisions or rendering.
 *
 * The anchor coasts about the bubble's reference body. Ships in it feel only the difference
 * between their gravity and the anchor's ({@link #tidal}); thrust and contacts come from Sable.
 * All ships in a bubble use the bubble's reference body, so their relative motion is consistent.
 *
 * Moving the anchor ({@link #reanchor}) and changing reference body ({@link #rebase}) act on the
 * whole bubble at one instant: canonical states never change, and neither do relative positions
 * or velocities in Minecraft.
 */
public final class SpaceBubble {
    public final D3 slot;
    private SolarSystem.State anchor;

    public SpaceBubble(D3 slot, SolarSystem.State anchor) {
        this.slot = slot;
        this.anchor = anchor;
    }

    public static D3 mirror(D3 v) { return new D3(v.x(), v.y(), -v.z()); }

    public SolarSystem.State anchor() { return anchor; }
    public SolarSystem.Body ref() { return anchor.ref(); }

    /** Anchor state at time t (two-body coast about the reference body; no SOI switching here). */
    public SolarSystem.State anchorAt(double t) {
        return t == anchor.t() ? anchor : anchor.coast(t - anchor.t());
    }

    /** Advance the stored anchor to t (does not move anything in Minecraft). */
    public void advance(double t) { anchor = anchorAt(t); }

    public D3[] toMC(SolarSystem.State s) {
        SolarSystem.State a = anchorAt(s.t());
        return new D3[]{slot.add(mirror(s.r().sub(a.r()))), mirror(s.v().sub(a.v()))};
    }

    public SolarSystem.State fromMC(D3 pMC, D3 vMC, double t) {
        SolarSystem.State a = anchorAt(t);
        return new SolarSystem.State(t, a.r().add(mirror(pMC.sub(slot))), a.v().add(mirror(vMC)), a.ref());
    }

    /** Extra acceleration (Minecraft axes) for a body at pMC: g_ref(ship) - g_ref(anchor). */
    public D3 tidal(D3 pMC, double t) {
        SolarSystem.State a = anchorAt(t);
        D3 ra = a.relR();
        D3 rs = ra.add(mirror(pMC.sub(slot)));
        double mu = a.ref().mu;
        return mirror(Kepler.gravity(mu, rs).sub(Kepler.gravity(mu, ra)));
    }

    /**
     * Move the anchor to a new canonical state at the same time. Returns {dp, dv}: the offset to add
     * to EVERY ship's (and loose entity's) Minecraft position and velocity in this same tick.
     */
    public D3[] reanchor(SolarSystem.State next) {
        SolarSystem.State a = anchorAt(next.t());
        anchor = next.ref() == a.ref() ? next : next.rebase(a.ref());
        return new D3[]{mirror(a.r().sub(next.r())), mirror(a.v().sub(next.v()))};
    }

    /** Change the reference body (anchor crossed an SOI boundary). Minecraft coordinates do not move. */
    public void rebase(SolarSystem.Body next, double t) {
        anchor = anchorAt(t).rebase(next);
    }
}
