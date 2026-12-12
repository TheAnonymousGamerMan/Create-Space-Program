package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Fronts, air masses and squall lines (W2): part of the one weather model. Pure (no Minecraft);
 * WeatherSim calls it each step.
 *
 * <h2>Fronts</h2>
 * A front is a line on the sphere (unit-vector points), so it runs on across cube faces without a
 * break. Its cold side is one side of the line; across it the air masses differ by its contrast
 * (deg C). Kinds: cold (cold air advancing), warm (warm air advancing), stationary (neither) and
 * occluded (the cold front has caught the warm front; cool air both sides, warm air lifted).
 * <ul>
 * <li>Fronts of lows: when a low forms where the air has a strong enough temperature contrast
 *     (baroclinic zone), it may get a cold front, or a cold and a warm front, not always both, and
 *     none in the tropics or in weak contrast. They hang from the low: the cold front swings round
 *     it faster than the warm front (counter-clockwise in the north, clockwise in the south), so
 *     the warm sector closes; once narrow, the fronts occlude from the low outward; as the low
 *     fills they weaken and dissipate.</li>
 * <li>Free fronts: stationary fronts forming on their own along strong temperature contrasts away
 *     from lows (and any kind forced by command). They drift with the steering wind; cold and warm
 *     ones also advance toward their warm or cold side.</li>
 * </ul>
 * <h2>What a front does</h2>
 * Within a few widths: the air masses are pulled toward the contrast (cold side cooler and drier,
 * warm side warmer and moister); the advancing air pushes toward the other side, and low-level
 * winds converge on the line (so the boundary's motion relative to the air masses is what the
 * chart sees); lift: a narrow band at a cold front, a broad band ahead (on the cold side) of a warm
 * front, a weak overrunning band at a stationary front, a band along an occlusion.
 * <h2>Squall lines</h2>
 * Lines of storms that form only where it is moist, unstable (warm humid air near the ground,
 * strongest in the afternoon over land) and converging: sometimes ahead of a cold front, rarely on
 * their own. They run fast toward the warm side, with storms, gusts and heavy rain along a narrow
 * line and lighter rain behind it, and die away when the air under them stabilises.
 */
public final class Fronts {
    private Fronts() {}

    public static final int COLD = 0, WARM = 1, STATIONARY = 2, OCCLUDED = 3;
    public static final String[] NAMES = {"cold", "warm", "stationary", "occluded"};

    /** Half-width of a front (radians; about 1.2 grid cells at 32 per face). */
    public static final double WIDTH = 0.06;

    /** A front: kind, points (x, y, z triples, unit vectors), which side is cold, contrast (deg C), age and life (h). */
    public static final class Front {
        public int id, kind, system = -1;
        public double[] pts;
        /** +1: the cold side is where (p_i x p_i+1) . x > 0, -1 the other side */
        public double coldSign = 1;
        public double contrast, age, life;
        /** advance toward the warm (cold front) or cold (warm front) side, radians per hour */
        public double speed;

        public Front copy() {
            Front f = new Front();
            f.id = id; f.kind = kind; f.system = system; f.pts = pts.clone(); f.coldSign = coldSign;
            f.contrast = contrast; f.age = age; f.life = life; f.speed = speed;
            return f;
        }

        public int count() { return pts.length / 3; }

        public V3 point(int i) { return new V3(pts[3 * i], pts[3 * i + 1], pts[3 * i + 2]); }

        /** How strong it is now (deg C), tapering in over its first hours and out at the end of its life (free fronts). */
        public double strength() {
            if (system >= 0) return contrast;
            double in = Math.min(1, age / 1.0), out = Math.min(1, Math.max(0, (life - age) / Math.max(1, 0.25 * life)));
            return contrast * in * out;
        }
    }

    /** A squall line: points, the unit direction it runs (body-fixed, at its middle), speed (rad/h), intensity 0..1, age and life (h). */
    public static final class Squall {
        public int id;
        public double[] pts;
        public double mx, my, mz;
        public double speed, intensity, age, life;

        public Squall copy() {
            Squall q = new Squall();
            q.id = id; q.pts = pts.clone(); q.mx = mx; q.my = my; q.mz = mz;
            q.speed = speed; q.intensity = intensity; q.age = age; q.life = life;
            return q;
        }
    }

    // ------------------------------------------------------------------ geometry

    static V3 east(V3 c) {
        double l = Math.hypot(c.x(), c.z());
        return l < 1e-9 ? new V3(0, 0, 1) : new V3(-c.z() / l, 0, c.x() / l);
    }

    static V3 north(V3 c) {
        return east(c).cross(c).normalize();
    }

    /** The point a distance a (radians) from c along bearing (degrees clockwise from north). */
    public static V3 move(V3 c, double bearingDeg, double a) {
        double b = Math.toRadians(bearingDeg);
        V3 d = north(c).scale(Math.cos(b)).add(east(c).scale(Math.sin(b)));
        return c.scale(Math.cos(a)).add(d.scale(Math.sin(a))).normalize();
    }

    /** A curved line from s: bearing turning by curve degrees over its length. */
    static double[] line(V3 s, double bearing, double length, double curve, int n) {
        double[] p = new double[3 * n];
        for (int i = 0; i < n; i++) {
            double t = i / (double) (n - 1);
            V3 q = i == 0 ? s : move(s, bearing + curve * t, length * t);
            p[3 * i] = q.x(); p[3 * i + 1] = q.y(); p[3 * i + 2] = q.z();
        }
        return p;
    }

    /**
     * Signed angular distance (radians) from x to a front, positive on its cold side, and
     * {distance, how far along (0..1), local cold-side unit normal x, y, z}. Ends are rounded.
     */
    public static double[] distance(Front f, V3 x) {
        return distance(new Geometry(f), x);
    }

    /** A front moves between steps, but its segments are identical for every cell in a step. */
    private static final class Geometry {
        final V3[] points, normals;
        final double[] lengths;
        final double total, coldSign;

        Geometry(Front f) {
            int n = f.count();
            points = new V3[n];
            normals = new V3[n - 1];
            lengths = new double[n - 1];
            coldSign = f.coldSign;
            double sum = 0;
            for (int i = 0; i < n; i++) points[i] = f.point(i);
            for (int i = 0; i + 1 < n; i++) {
                V3 a = points[i], b = points[i + 1];
                lengths[i] = Math.acos(clamp(a.dot(b), -1, 1));
                sum += lengths[i];
                V3 normal = a.cross(b);
                double len = normal.length();
                if (len >= 1e-12) normals[i] = normal.scale(1 / len);
            }
            total = sum;
        }

        boolean near(V3 x, double cutoff) {
            for (V3 point : points) if (point.dot(x) > cutoff) return true;
            return false;
        }
    }

    private static double[] distance(Geometry line, V3 x) {
        double best = Double.MAX_VALUE, sign = 1, along = 0;
        double nx = 0, ny = 0, nz = 0;
        double[] segLen = line.lengths;
        double total = line.total;
        double run = 0;
        for (int i = 0; i < segLen.length; i++) {
            V3 a = line.points[i], b = line.points[i + 1], nrm = line.normals[i];
            // Distance to the infinite great circle bounds the distance to its segment.
            if (nrm == null || Math.abs(nrm.dot(x)) > best + 1e-10) {
                run += segLen[i];
                continue;
            }
            double off = Math.asin(clamp(nrm.dot(x), -1, 1)); // signed, from the great circle
            // where along: project onto the plane of the segment
            V3 proj = x.add(nrm.scale(-nrm.dot(x))).normalize();
            double ta = Math.acos(clamp(a.dot(proj), -1, 1)), tb = Math.acos(clamp(b.dot(proj), -1, 1));
            double d, t;
            if (Math.abs(ta + tb - segLen[i]) < 1e-6) { d = Math.abs(off); t = (run + ta) / Math.max(1e-9, total); }
            else {
                double da = Math.acos(clamp(a.dot(x), -1, 1)), db = Math.acos(clamp(b.dot(x), -1, 1));
                if (da < db) { d = da; t = run / Math.max(1e-9, total); } else { d = db; t = (run + segLen[i]) / Math.max(1e-9, total); }
            }
            if (d < best) {
                best = d;
                sign = Math.signum(off) == 0 ? 1 : Math.signum(off);
                along = t;
                nx = nrm.x(); ny = nrm.y(); nz = nrm.z();
            }
            run += segLen[i];
        }
        double cs = line.coldSign;
        return new double[]{best * sign * cs, along, nx * cs, ny * cs, nz * cs};
    }

    // ------------------------------------------------------------------ lows' fronts

    /** Bearing (deg) pointing toward the equator from a low in hemisphere h (+1 north, -1 south). */
    static double equatorward(double h) { return h > 0 ? 180 : 0; }

    /**
     * The fronts of a low now, from its front state (see WeatherSim.System3): cold, warm and
     * occluded parts as lines. Empty when it has none.
     */
    public static List<Front> ofSystem(WeatherSim.System3 x) {
        List<Front> out = new ArrayList<>();
        if (x.fronts == 0 || x.amp >= 0) return out;
        V3 c = new V3(x.x, x.y, x.z).normalize();
        double h = Math.signum(x.y) == 0 ? 1 : Math.signum(x.y);
        double strength = x.frontContrast * Math.max(0, x.strength()) * (1 - 0.5 * Math.min(1, x.occlusion / Math.max(1e-9, x.frontLength)));
        if (strength <= 0.05) return out;
        double occB = (x.coldBearing + x.warmBearing) / 2;
        V3 start = x.occlusion > 1e-4 ? move(c, occB, x.occlusion) : c;
        double rest = Math.max(0.2 * x.frontLength, x.frontLength - x.occlusion);
        // the warm sector: between the warm and cold fronts on the equator side; its middle marks the warm side
        V3 warmMid = move(start, (x.coldBearing + x.warmBearing) / 2 + (h > 0 ? 0 : 0), 0.5 * rest);
        if ((x.fronts & 1) != 0) {
            Front f = new Front();
            f.kind = COLD; f.system = x.id; f.id = x.id * 4; f.contrast = strength;
            f.pts = line(start, x.coldBearing, rest, h * 18, 8); // bows a little toward the warm sector
            f.coldSign = coldSignAgainst(f, warmMid);
            out.add(f);
        }
        if ((x.fronts & 2) != 0) {
            Front f = new Front();
            f.kind = WARM; f.system = x.id; f.id = x.id * 4 + 1; f.contrast = strength * 0.8;
            f.pts = line(start, x.warmBearing, rest * 0.85, -h * 12, 8);
            f.coldSign = coldSignAgainst(f, warmMid);
            out.add(f);
        }
        if (x.occlusion > 1e-4) {
            Front f = new Front();
            f.kind = OCCLUDED; f.system = x.id; f.id = x.id * 4 + 2; f.contrast = strength * 0.5;
            f.pts = line(c, occB, x.occlusion, 0, 5);
            f.coldSign = 1;
            out.add(f);
        }
        return out;
    }

    /** Cold-side sign that puts the given warm-air point on the warm side. */
    static double coldSignAgainst(Front f, V3 warm) {
        f.coldSign = 1;
        double s = distance(f, warm)[0];
        return s > 0 ? -1 : 1;
    }

    /**
     * Fronts of lows over a step: form where a young low sits in enough temperature contrast
     * (gradient across its radius); swing round (cold faster than warm), occlude once the warm
     * sector is narrow, weaken and go as the low fills. gradAt gives the temperature contrast
     * (deg C) across a system's radius at its centre.
     */
    public static void evolve(WeatherSim.System3 x, double contrastHere, SplittableRandom rng, double dt) {
        if (x.amp >= 0) { x.fronts = 0; return; }
        double h = Math.signum(x.y) == 0 ? 1 : Math.signum(x.y);
        double latDeg = Math.toDegrees(Math.asin(clamp(x.y, -1, 1)));
        double f = x.age / x.life;
        if (x.fronts == 0 && !x.frontsDone && f < 0.35 && Math.abs(latDeg) > 18 && contrastHere > 4) {
            // frontogenesis, not certain: more likely in stronger contrast
            if (rng.nextDouble() < Math.min(1, 0.1 * (contrastHere - 3)) * dt) {
                // a warm front too only in strong contrast, and not always
                x.fronts = 1 | (contrastHere > 7 && rng.nextDouble() < 0.6 ? 2 : 0);
                x.frontContrast = clamp(contrastHere, 4, 14);
                double e = equatorward(h);
                x.coldBearing = e + h * 20;
                x.warmBearing = e - h * 70;
                x.frontLength = 0.6 * x.radius;
                x.occlusion = 0;
                x.frontsDone = true;
            }
        }
        if (x.fronts == 0) return;
        // swing round the low (cyclonically): the cold front faster, so the warm sector closes
        double rateC = 160.0 / x.life, rateW = 0.4 * rateC; // degrees per hour (the warm sector closes over about two thirds of its life)
        double sector = h * (x.coldBearing - x.warmBearing);
        if (sector > 8) {
            x.coldBearing -= h * rateC * dt;
            x.warmBearing -= h * rateW * dt;
        } else {
            x.coldBearing -= h * rateW * dt;
            x.warmBearing -= h * rateW * dt;
        }
        x.frontLength = Math.min(2.2 * x.radius, x.frontLength + 2.2 * x.radius / (0.2 * x.life) * dt);
        // occlusion: once the warm sector is narrow, from the low outward
        if ((x.fronts & 3) == 3 && h * (x.coldBearing - x.warmBearing) < 30) x.occlusion = Math.min(0.8 * x.frontLength, x.occlusion + 0.8 * x.frontLength / (0.25 * x.life) * dt);
        // weakening: late in life the contrast goes; the warm front first
        if (f > 0.6) x.frontContrast -= x.frontContrast * Math.min(1, dt / (0.12 * x.life));
        if (f > 0.55 && (x.fronts & 2) != 0 && x.frontContrast < 5) x.fronts &= ~2;
        if (x.frontContrast < 1.5 || f > 0.97) x.fronts = 0; // frontolysis
    }

    /** Free fronts over a step: age, drift with the steering wind at their middle, advance by kind. */
    public static void move(Front fr, double[] windAtMiddle, double dt) {
        fr.age += dt;
        int n = fr.count();
        V3 mid = fr.point(n / 2);
        double[] d = distance(fr, mid);
        V3 coldN = new V3(d[2], d[3], d[4]); // toward the cold side
        double adv = fr.kind == COLD ? -fr.speed : fr.kind == WARM ? fr.speed : 0; // + toward cold side
        double vx = windAtMiddle[0] + coldN.x() * adv, vy = windAtMiddle[1] + coldN.y() * adv, vz = windAtMiddle[2] + coldN.z() * adv;
        for (int i = 0; i < n; i++) {
            V3 p = fr.point(i);
            double[] t = CubeGrid.project(vx, vy, vz, p.x(), p.y(), p.z());
            V3 q = p.add(new V3(t[0], t[1], t[2]).scale(dt)).normalize();
            fr.pts[3 * i] = q.x(); fr.pts[3 * i + 1] = q.y(); fr.pts[3 * i + 2] = q.z();
        }
    }

    /**
     * A free front (debug, tests): through centre, its cold side toward coldSide (bearing, deg),
     * the line across that; length (rad), contrast (deg C), life (h); u = steering speed (rad/h).
     * Cold fronts advance toward their warm side, warm fronts toward their cold side.
     */
    public static Front free(int kind, V3 centre, double coldSide, double length, double contrast, double life, int id, double u) {
        Front f = new Front();
        f.id = id; f.kind = kind; f.contrast = contrast; f.life = life; f.age = 1.0; // starts at full strength
        double along = coldSide + 90;
        // a great circle through the centre, out both ways (a line set off from one end would curve
        // away from the centre at high latitudes)
        int n = 9;
        f.pts = new double[3 * n];
        for (int i = 0; i < n; i++) {
            double a = length * (i / (double) (n - 1) - 0.5);
            V3 q = a < 0 ? move(centre, along + 180, -a) : move(centre, along, a);
            f.pts[3 * i] = q.x(); f.pts[3 * i + 1] = q.y(); f.pts[3 * i + 2] = q.z();
        }
        f.coldSign = coldSignAgainst(f, move(centre, coldSide + 180, 0.05));
        f.speed = kind == COLD ? 0.8 * u : kind == WARM ? 0.5 * u : 0;
        return f;
    }

    // ------------------------------------------------------------------ effects on the fields

    /** What the fronts and squall lines do to each cell this step. */
    public static final class Effects {
        public final double[] dT, moist, lift, wx, wy, wz, storm;
        public Effects(int n) {
            dT = new double[n]; moist = new double[n]; lift = new double[n];
            wx = new double[n]; wy = new double[n]; wz = new double[n]; storm = new double[n];
        }
    }

    /**
     * Adds the effects of a front (cold side positive): air-mass contrast, drying behind and
     * moistening ahead, convergence and the advancing air's push (u = steering speed), and the
     * kind's lift band.
     */
    public static void addFront(CubeGrid g, Front f, Effects e, double u) {
        double str = f.strength();
        if (str <= 0.05) return;
        double w = WIDTH;
        Geometry geometry = new Geometry(f);
        int n = g.cells;
        for (int k = 0; k < n; k++) {
            V3 x = new V3(g.cx[k], g.cy[k], g.cz[k]);
            // quick reject: far from every point
            if (!geometry.near(x, Math.cos(0.5))) continue;
            double[] d = distance(geometry, x);
            double s = d[0];
            if (Math.abs(s) > 5 * w) continue;
            double along = d[1];
            double ends = smooth(Math.min(along, 1 - along) / 0.12); // tapers at the ends
            ends = 0.3 + 0.7 * ends;
            double r = s / w;
            double nx = d[2], ny = d[3], nz = d[4]; // toward the cold side
            double near1 = Math.exp(-r * r / 4);
            // air masses: cold side cooler and drier, warm side warmer and moister (occluded: cool pool, little step)
            if (f.kind != OCCLUDED) {
                e.dT[k] += -0.5 * str * Math.tanh(r) * ends * Math.exp(-Math.max(0, Math.abs(r) - 3) / 2);
                e.moist[k] += -Math.tanh(r) * 0.8 * near1 * ends;
            } else {
                e.dT[k] += -0.15 * str * Math.exp(-r * r / 2) * ends;
            }
            // winds: converge on the line from both sides; the advancing air pushes across
            double convK = f.kind == COLD ? 0.25 : f.kind == OCCLUDED ? 0.15 : 0.06;
            double conv = convK * u * Math.min(1, str / 6) * Math.exp(-r * r / 2.25) * ends;
            double sx = -Math.signum(r) * conv, push = 0;
            if (f.kind == COLD && r > -0.5) push = -0.7 * u * Math.min(1, str / 6) * Math.exp(-r * r / 9) * ends; // cold air toward the warm side
            if (f.kind == WARM && r < 0.5) push = 0.6 * u * Math.min(1, str / 6) * Math.exp(-r * r / 9) * ends;  // warm air toward the cold side
            double[] t = CubeGrid.project(nx, ny, nz, x.x(), x.y(), x.z());
            double tl = Math.sqrt(t[0] * t[0] + t[1] * t[1] + t[2] * t[2]);
            if (tl > 1e-9) {
                double a = (sx + push) / tl;
                e.wx[k] += t[0] * a; e.wy[k] += t[1] * a; e.wz[k] += t[2] * a;
            }
            // lift band by kind
            double band = switch (f.kind) {
                case COLD -> 1.0 * Math.exp(-sq((r - 0.2) / 0.7));
                case WARM -> 0.6 * Math.exp(-sq((r - 1.6) / 1.3));
                case STATIONARY -> 0.35 * Math.exp(-sq((r - 0.8) / 1.2));
                default -> 0.7 * Math.exp(-sq(r / 1.0));
            };
            e.lift[k] += band * Math.min(1, str / 6) * ends;
        }
    }

    /** Adds a squall line: storms and gusts along a narrow line, lighter rain behind. */
    public static void addSquall(CubeGrid g, Squall q, Effects e) {
        if (q.intensity <= 0.02) return;
        Front line = new Front();
        line.pts = q.pts;
        line.coldSign = 1;
        Geometry geometry = new Geometry(line);
        double w = 0.6 * WIDTH;
        V3 m = new V3(q.mx, q.my, q.mz);
        for (int k = 0; k < g.cells; k++) {
            V3 x = new V3(g.cx[k], g.cy[k], g.cz[k]);
            if (!geometry.near(x, Math.cos(0.4))) continue;
            double[] d = distance(geometry, x);
            double s = d[0];
            // which way is "ahead": the side the line runs toward
            V3 nrm = new V3(d[2], d[3], d[4]);
            double ahead = Math.signum(nrm.dot(m)) == 0 ? 1 : Math.signum(nrm.dot(m));
            double r = s * ahead / w; // > 0 ahead of the line
            double along = d[1], ends = 0.3 + 0.7 * smooth(Math.min(along, 1 - along) / 0.15);
            double core = Math.exp(-r * r) * q.intensity * ends;
            double trail = (r < 0 ? Math.exp(-sq((r + 2.5) / 2.0)) : 0) * 0.5 * q.intensity * ends;
            e.storm[k] = Math.max(e.storm[k], core);
            e.lift[k] += 1.4 * core + 0.4 * trail;
            e.moist[k] += 0.6 * (core + trail);
            // gust out ahead of the line
            double[] t = CubeGrid.project(m.x(), m.y(), m.z(), x.x(), x.y(), x.z());
            double gust = 0.6 * core * q.speed;
            e.wx[k] += t[0] * gust; e.wy[k] += t[1] * gust; e.wz[k] += t[2] * gust;
        }
    }

    // ------------------------------------------------------------------ squall lines

    /**
     * How unstable the air near the ground is (0..1): warm and humid, more in the afternoon sun
     * and over land. t, td in deg C; cosZ the Sun's height.
     */
    public static double instability(double t, double td, double cosZ, boolean sea) {
        double i = smooth((t - 18) / 10) * smooth((td - 12) / 8);
        return clamp(i * (0.55 + 0.45 * Math.max(0, cosZ)) * (sea ? 0.65 : 1.0), 0, 1);
    }

    /**
     * Chance per weather hour that a squall line forms ahead of a cold front: none in stable air
     * (instability below 0.45), rising to 0.35 in very unstable air, scaled by the front's strength (deg C).
     */
    public static double squallChance(double instability, double frontStrength) {
        return 0.35 * smooth((instability - 0.45) / 0.3) * Math.min(1, frontStrength / 8);
    }

    /**
     * Runs a squall line one step: forward, age. It builds up over its first hour, then holds only
     * as strong as the air under it is unstable (instabilityUnder 0..1, Fronts.instability), and
     * after its life it dies away within about two hours. Nov 30: they never went away. Every step
     * pulled the intensity back toward full strength, which out-ran the decay (it settled near 0.34
     * even long past its life, never reaching the 0.03 at which a line is removed).
     */
    public static void advance(Squall q, double instabilityUnder, double dt) {
        q.age += dt;
        int n = q.pts.length / 3;
        V3 m = new V3(q.mx, q.my, q.mz);
        for (int i = 0; i < n; i++) {
            V3 p = new V3(q.pts[3 * i], q.pts[3 * i + 1], q.pts[3 * i + 2]);
            double[] t = CubeGrid.project(m.x(), m.y(), m.z(), p.x(), p.y(), p.z());
            V3 v = new V3(t[0], t[1], t[2]);
            double l = v.length();
            if (l < 1e-9) continue;
            V3 qn = p.add(v.scale(q.speed * dt / l)).normalize();
            q.pts[3 * i] = qn.x(); q.pts[3 * i + 1] = qn.y(); q.pts[3 * i + 2] = qn.z();
        }
        // keep the travel direction tangent at the middle
        V3 mid = new V3(q.pts[3 * (n / 2)], q.pts[3 * (n / 2) + 1], q.pts[3 * (n / 2) + 2]);
        double[] t = CubeGrid.project(m.x(), m.y(), m.z(), mid.x(), mid.y(), mid.z());
        double l = Math.sqrt(t[0] * t[0] + t[1] * t[1] + t[2] * t[2]);
        if (l > 1e-9) { q.mx = t[0] / l; q.my = t[1] / l; q.mz = t[2] / l; }
        boolean young = q.age < 1, old = q.age > q.life;
        double target = young ? 1 : old ? 0 : Math.min(1, instabilityUnder / 0.6);
        q.intensity += (target - q.intensity) * Math.min(1, dt / (young ? 0.5 : 1.0));
        double decay = (1 - instabilityUnder) * 0.8 + (old ? 2 : 0);
        q.intensity -= q.intensity * Math.min(1, decay * dt);
    }

    /** A squall line parallel to a cold front, ahead of it (on its warm side) by dist radians, running toward the warm side. */
    public static Squall aheadOf(Front cold, double dist, double speed, double life, int id) {
        Squall q = new Squall();
        q.id = id;
        int n = cold.count();
        int from = n / 5, to = n - n / 5; // the middle part of the front
        int m = Math.max(2, to - from);
        q.pts = new double[3 * m];
        V3 dirMid = null;
        for (int i = 0; i < m; i++) {
            V3 p = cold.point(from + i);
            double[] d = distance(cold, p);
            V3 toWarm = new V3(-d[2], -d[3], -d[4]); // away from the cold side
            double[] t = CubeGrid.project(toWarm.x(), toWarm.y(), toWarm.z(), p.x(), p.y(), p.z());
            V3 tw = new V3(t[0], t[1], t[2]).normalize();
            V3 a = p.scale(Math.cos(dist)).add(tw.scale(Math.sin(dist))).normalize();
            q.pts[3 * i] = a.x(); q.pts[3 * i + 1] = a.y(); q.pts[3 * i + 2] = a.z();
            if (i == m / 2) dirMid = tw;
        }
        if (dirMid == null) dirMid = new V3(1, 0, 0);
        q.mx = dirMid.x(); q.my = dirMid.y(); q.mz = dirMid.z();
        q.speed = speed;
        q.life = life;
        q.intensity = 0;
        return q;
    }

    static double sq(double v) { return v * v; }
    static double clamp(double v, double lo, double hi) { return v < lo ? lo : v > hi ? hi : v; }
    static double smooth(double x) { x = clamp(x, 0, 1); return x * x * (3 - 2 * x); }
}
