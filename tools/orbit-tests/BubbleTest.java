import com.spacemod.orbit.*;
import com.spacemod.orbit.BubblePlanner.*;
import java.util.*;

/** Offline checks of the bubble planner (which units share a frame) and of state preservation. */
public class BubbleTest {
    static int fails = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "ok   " : "FAIL ") + what); if (!ok) fails++; }

    static Unit box(String id, int bubble, D3 c, D3 half, D3 v, boolean ship) {
        return new Unit(id, bubble, c.sub(half), c.add(half), v, ship);
    }

    /** Moving units in straight lines; planner each tick; bubble ids follow the plan. */
    static final class Sim {
        final List<String> ids = new ArrayList<>();
        final Map<String, D3> pos = new HashMap<>(), vel = new HashMap<>(), half = new HashMap<>();
        final Map<String, Integer> bubble = new HashMap<>();
        int next = 100, switches = 0;
        boolean overSeen = false;
        void add(String id, D3 p, D3 v, D3 h, int b) { ids.add(id); pos.put(id, p); vel.put(id, v); half.put(id, h); bubble.put(id, b); }
        List<Unit> units() {
            List<Unit> u = new ArrayList<>();
            for (String id : ids) u.add(box(id, bubble.get(id), pos.get(id), half.get(id), vel.get(id), true));
            return u;
        }
        void step(double dt) {
            Plan p = BubblePlanner.plan(units());
            for (Cluster c : p.clusters()) {
                overSeen |= c.overCapacity();
                int b = c.bubble() >= 0 ? c.bubble() : next++;
                for (String id : c.units()) if (bubble.get(id) != b) { bubble.put(id, b); switches++; }
            }
            for (String id : ids) pos.put(id, pos.get(id).fma(dt, vel.get(id)));
        }
        boolean together(String a, String b) { return bubble.get(a).equals(bubble.get(b)); }
        double gap(String a, String b) { return BubblePlanner.gap(box(a, 0, pos.get(a), half.get(a), vel.get(a), true), box(b, 0, pos.get(b), half.get(b), vel.get(b), true)); }
    }

    /** Approach: returns {gap at merge, seconds before contact at merge}; NaN if never merged before contact. */
    static double[] approach(D3 pa, D3 va, D3 pb, D3 vb, D3 half, double dt, double maxT) {
        Sim s = new Sim();
        s.add("A", pa, va, half, 0);
        s.add("B", pb, vb, half, 1);
        double mergeGap = Double.NaN, mergeT = Double.NaN;
        for (double t = 0; t < maxT; t += dt) {
            s.step(dt);
            if (Double.isNaN(mergeGap) && s.together("A", "B")) {
                mergeGap = s.gap("A", "B"); mergeT = t;
                D3 pa2 = s.pos.get("A"), pb2 = s.pos.get("B");
                D3 lo = new D3(Math.min(pa2.x(), pb2.x()), Math.min(pa2.y(), pb2.y()), Math.min(pa2.z(), pb2.z())).sub(half);
                D3 hi = new D3(Math.max(pa2.x(), pb2.x()), Math.max(pa2.y(), pb2.y()), Math.max(pa2.z(), pb2.z())).add(half);
                if (!BubblePlanner.fits(lo, hi)) MERGED_OVER[0]++;
            }
            if (s.gap("A", "B") <= 0) return new double[]{mergeGap, Double.isNaN(mergeT) ? Double.NaN : t - mergeT, s.switches};
        }
        return new double[]{mergeGap, Double.NaN, s.switches};
    }

    static final int[] MERGED_OVER = {0};

    public static void main(String[] args) {
        D3 h100 = new D3(50, 50, 50), h10 = new D3(5, 5, 5), zero = D3.ZERO;

        System.out.println("--- bounds, not centre distance");
        Unit a = box("a", 0, new D3(0, 0, 0), new D3(100, 20, 100), zero, true);
        check(BubblePlanner.link(a, box("b", 1, new D3(600, 0, 0), new D3(100, 20, 100), zero, true)) == Link.KEEP, "two 200 m ships, centres 600 m apart: gap 400 m -> KEEP (not merged)");
        check(BubblePlanner.link(a, box("b", 1, new D3(450, 0, 0), new D3(100, 20, 100), zero, true)) == Link.MERGE, "centres 450 m apart: gap 250 m -> MERGE (centre distance alone would say 450)");
        check(BubblePlanner.link(a, box("p", 1, new D3(130, 0, 0), new D3(0.3, 0.9, 0.3), zero, false)) == Link.MUST, "an EVA player 30 m off the hull -> MUST share the ship's frame");

        System.out.println("--- approaches (planner every tick, straight-line motion)");
        double[] r = approach(new D3(0, 0, 0), zero, new D3(3000, 0, 0), new D3(-5, 0, 0), h100, 0.05, 1000);
        check(!Double.isNaN(r[1]) && r[0] <= 300.01 && r[0] > 250, String.format("slow 5 m/s approach: merged at gap %.1f m, %.0f s before contact, %d switch(es)", r[0], r[1], (int) r[2]));
        r = approach(new D3(0, 0, 0), new D3(200, 0, 0), new D3(30000, 0, 0), new D3(-200, 0, 0), h100, 0.05, 200);
        // Both hulls must fit. Sim.step records the gap after one more tick of travel.
        double firstFitGap = 2 * BubblePlanner.CAP_XZ - 4 * h100.x();
        double gapAtPlan = r[0] + 400 * 0.05;
        check(r[1] > 0 && gapAtPlan <= firstFitGap + 1e-6 && gapAtPlan + 400 * 0.05 > firstFitGap,
                String.format("head-on 400 m/s closing, horizontal: merged at first fit, gap %.0f m, %.2f s before contact", gapAtPlan, r[1] + 0.05));
        r = approach(new D3(0, 0, 0), new D3(0, 300, 0), new D3(0, 20000, 0), new D3(0, -300, 0), h100, 0.05, 200);
        check(!Double.isNaN(r[1]) && r[0] <= 2 * BubblePlanner.CAP_Y, String.format("head-on 600 m/s closing, vertical: merged as soon as both fit (gap %.0f m), %.1f s before contact", r[0], r[1]));
        r = approach(new D3(0, 0, 0), new D3(0, 500, 0), new D3(0, 20000, 0), new D3(0, -500, 0), h10, 0.05, 80);
        check(!Double.isNaN(r[1]) && r[1] > 0.25, String.format("extreme 1 km/s vertical closing: merged %.2f s (%d ticks) before contact at gap %.0f m", r[1], (int) Math.round(r[1] / 0.05), r[0]));
        check(MERGED_OVER[0] == 0, "every merge above happened only once the pair fit in one bubble (" + MERGED_OVER[0] + " merged over capacity)");
        Sim fly = new Sim();
        fly.add("A", new D3(0, 0, 0), zero, h100, 0);
        fly.add("B", new D3(-20000, 0, 2000), new D3(300, 0, 0), h100, 1);
        for (int i = 0; i < 3000; i++) fly.step(0.05);
        check(fly.switches == 0, "a 300 m/s flyby 2 km to the side never merges");

        System.out.println("--- hysteresis");
        Sim jit = new Sim();
        jit.add("A", new D3(0, 0, 0), zero, h10, 0);
        jit.add("B", new D3(300, 0, 0), zero, h10, 1);
        for (int i = 0; i < 4000; i++) {
            double x = 310 + 15 * Math.sin(i * 0.05); // gap 280..310 around the merge threshold
            jit.pos.put("B", new D3(x, 0, 0)); jit.vel.put("B", new D3(15 * Math.cos(i * 0.05), 0, 0));
            jit.step(0.05);
        }
        check(jit.switches == 1, "jitter around the merge distance: merged once, never split again (" + jit.switches + " switch)");
        Sim jit2 = new Sim();
        jit2.add("A", new D3(0, 0, 0), zero, h10, 0);
        jit2.add("B", new D3(810, 0, 0), zero, h10, 1);
        for (int i = 0; i < 4000; i++) { jit2.pos.put("B", new D3(810 + 10 * Math.sin(i * 0.05), 0, 0)); jit2.step(0.05); }
        check(jit2.switches == 0, "apart, jitter around the split distance: never merges");
        Sim osc = new Sim();
        osc.add("A", new D3(0, 0, 0), zero, h10, 0);
        osc.add("B", new D3(250, 0, 0), zero, h10, 0);
        for (int i = 0; i < 4000; i++) { double x = 460 + 250 * Math.sin(i * 0.005); osc.pos.put("B", new D3(x, 0, 0)); osc.vel.put("B", new D3(25 * Math.cos(i * 0.005), 0, 0)); osc.step(0.05); }
        check(osc.switches == 0, "together, separation swinging 200..700 m: stays one bubble");

        System.out.println("--- capacity and chains");
        Sim chain = new Sim();
        for (int i = 0; i < 4; i++) chain.add("S" + i, new D3(0, i * 250, 0), zero, h100, 0); // 850 m tall, gaps 150 m
        chain.step(0.05);
        Set<Integer> parts = new HashSet<>(chain.bubble.values());
        boolean allFit = true;
        for (int b : parts) {
            double lo = 1e18, hi = -1e18;
            for (String id : chain.ids) if (chain.bubble.get(id) == b) { lo = Math.min(lo, chain.pos.get(id).y() - 50); hi = Math.max(hi, chain.pos.get(id).y() + 50); }
            allFit &= hi - lo <= 2 * BubblePlanner.CAP_Y;
        }
        int sw = chain.switches;
        for (int i = 0; i < 200; i++) chain.step(0.05);
        check(parts.size() == 2 && allFit && chain.switches == sw, String.format("chain of 4 ships 850 m tall (gaps 150 m) in one bubble (room 800 m): cut into %d bubbles that fit, then stable", parts.size()));
        Sim stack = new Sim();
        for (int i = 0; i < 30; i++) stack.add("T" + i, new D3(0, i * 150, 0), zero, h100, 0);
        stack.step(0.05);
        check(stack.overSeen && new HashSet<>(stack.bubble.values()).size() == 1, "30 ships each 50 m from the next (4,500 m tall, room 800 m): reported over capacity, kept together");
        Sim join = new Sim();
        for (int i = 0; i < 3; i++) join.add("C" + i, new D3(0, i * 250, 0), zero, h100, 0); // 600 m tall, fits
        join.add("X", new D3(0, 500 + 250 + 300, 0), new D3(0, -2, 0), h100, 1);
        for (int i = 0; i < 4000; i++) join.step(0.05);
        boolean joinedTop = join.together("X", "C2");
        check(joinedTop, "a ship approaching the top of a nearly full chain joins the ships it will meet: X with C2 " + joinedTop);

        System.out.println("--- state preservation (exact frames)");
        SolarSystem s = SolarSystem.of(4096);
        SolarSystem.Body e = s.overworld;
        double r0 = e.radius + 500, v0 = Math.sqrt(e.mu / r0);
        SolarSystem.State anchorA = SolarSystem.State.fromRelative(10, e, new D3(r0, 0, 0), new D3(0, v0, 0));            // polar
        SolarSystem.State anchorB = SolarSystem.State.fromRelative(10, e, new D3(r0, 0, 600), new D3(0, v0 * 0.99, 3));   // nearby, different orbit
        SpaceBubble A = new SpaceBubble(new D3(0, 0, 0), anchorA), B = new SpaceBubble(new D3(100000, 0, 0), anchorB);
        D3[] ship1 = {new D3(12, 30, -4), new D3(0.5, -0.2, 0.1)}, ship2 = {new D3(14, 33, -1), new D3(0.5, -0.2, 0.1)}; // two bodies of one ship
        double t = 25;
        SolarSystem.State c1 = A.fromMC(ship1[0], ship1[1], t), c2 = A.fromMC(ship2[0], ship2[1], t);
        D3[] off = BubblePlanner.moveOffset(A, B, t);
        SolarSystem.State d1 = B.fromMC(ship1[0].add(off[0]), ship1[1].add(off[1]), t), d2 = B.fromMC(ship2[0].add(off[0]), ship2[1].add(off[1]), t);
        check(d1.r().sub(c1.r()).length() < 1e-6 && d1.v().sub(c1.v()).length() < 1e-9 && d2.r().sub(c2.r()).length() < 1e-6,
                String.format("merge A -> B: canonical position and velocity unchanged (%.1e m, %.1e m/s)", d1.r().sub(c1.r()).length(), d1.v().sub(c1.v()).length()));
        check(ship2[0].sub(ship1[0]).sub(ship2[0].add(off[0]).sub(ship1[0].add(off[0]))).length() < 1e-12, "merge: the two bodies' relative Minecraft position is unchanged (same offset for the whole group)");
        // split / recentre: the new anchor shares the old anchor's velocity -> no velocity change in Minecraft
        SolarSystem.State an = A.anchorAt(t);
        D3 shift = new D3(0, 900, 300);
        SpaceBubble C = new SpaceBubble(new D3(200000, 0, 0), new SolarSystem.State(t, an.r().add(shift), an.v(), an.ref()));
        D3[] offC = BubblePlanner.moveOffset(A, C, t);
        check(offC[1].length() < 1e-12, "moving to a bubble with the same velocity: velocity offset 0, only a position shift");
        // recentre onto the units with their average velocity: canonical states unchanged, all units same offset
        SpaceBubble Arec = new SpaceBubble(A.slot, A.anchor());
        SolarSystem.State u1 = Arec.fromMC(ship1[0], ship1[1], t), u2 = Arec.fromMC(ship2[0], ship2[1], t);
        D3 vAvg = u1.v().add(u2.v()).scale(0.5);
        D3[] rec = Arec.reanchor(new SolarSystem.State(t, an.r().add(shift), vAvg, an.ref()));
        SolarSystem.State w1 = Arec.fromMC(ship1[0].add(rec[0]), ship1[1].add(rec[1]), t);
        check(w1.r().sub(u1.r()).length() < 1e-6 && w1.v().sub(u1.v()).length() < 1e-9 && Arec.toMC(u1)[1].length() < 1.0,
                String.format("recentre with the units' average velocity: canonical state unchanged; the units are now nearly at rest in the frame (%.2f m/s)", Arec.toMC(u1)[1].length()));
        // the old rule (keep the anchor's velocity) could leave the anchor on an orbit through the planet
        SolarSystem.State bad = new SolarSystem.State(t, an.r().add(new D3(5, -1013, 3)), an.v(), an.ref());
        double peri = Orbit.of(e.mu, bad.relR(), bad.relV()).rp;
        check(peri < e.radius, String.format("(why: keeping the anchor velocity after a 1,013 m shift gives periapsis %.0f m, inside the %.0f m planet)", peri, e.radius));
        D3 rc = BubblePlanner.recenter(new D3(-10, 250, -10), new D3(10, 350, 10));
        check(rc != null && Math.abs(rc.y() - 300) < 1e-9, "a bubble whose ships drifted to y 250..350 recentres on them");
        check(BubblePlanner.recenter(new D3(-50, -40, -50), new D3(50, 60, 50)) == null, "a bubble with its ships around the anchor stays");

        System.out.println(fails == 0 ? "ALL PASSED" : fails + " FAILED");
        if (fails > 0) System.exit(1);
    }
}
