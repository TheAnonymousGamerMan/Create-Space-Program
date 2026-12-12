package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * One step of the planet's weather (Nov 29): a gameplay approximation on a CubeGrid, not an
 * atmospheric solver. Pure (no Minecraft): it runs on a background thread on a copy of the
 * state and immutable inputs, and can be tested offline.
 *
 * <h2>Units</h2>
 * Time is simulated weather hours: one in-game day (24,000 ticks = 20 real minutes) is 24 weather
 * hours, so 1 weather hour = 1,000 ticks = 50 real seconds. Distances are angles on the unit
 * sphere (radians); wind is in radians per weather hour (times the planet radius for metres).
 * Temperature in deg C, humidity and cloud water in g/kg, pressure as an anomaly in hPa,
 * precipitation as a rate of cloud water rained out (g/kg per hour; 1.5 = heavy).
 *
 * <h2>Model</h2>
 * <ul>
 * <li>Heating from the real Sun direction: a daily-mean equilibrium from latitude and the Sun's
 *     declination, plus a day/night swing from the Sun's height now (large on land, small on
 *     sea), less with height (lapse rate, scaled up for small planets) and under thick cloud.
 *     Temperature eases toward it: land in about 4 h, sea in about 36 h (a 24 h day gives land a
 *     few degrees of swing, gradually).</li>
 * <li>Pressure: drifting weather systems (lows and highs that grow, travel with the steering wind
 *     and fill again over 1-3 days) plus heat lows where it is warmer than its climate.</li>
 * <li>Wind: a zonal steering flow (trade winds, westerlies, polar easterlies) that carries a
 *     system across a cube face in {@code crossingDays}, plus a geostrophic-like turn around the
 *     pressure centres (weaker near the equator) and a friction part down the gradient.</li>
 * <li>Moisture: evaporation from the sea (warm, windy), carried by the wind with temperature and
 *     cloud water (conservative transport); condensation where air rises (convergence, lows,
 *     wind up slopes, hot afternoons over land), evaporation of cloud where it sinks; rain out
 *     above a cloud-water threshold, as snow below freezing; thunder where it rains hard in warm
 *     unstable air.</li>
 * <li>Forced weather (commands, tests): areas of rain, storm, snow or clear sky that drift with
 *     the wind and expire.</li>
 * </ul>
 */
public final class WeatherSim {
    private WeatherSim() {}

    /** Settings (WeatherConfig), fixed for one step. */
    public record Params(double crossingDays, double elevationScale, int systemsMin, int systemsMax, boolean sources,
                         double fogFrequency, double fogDensity, double fogThickness) {
        /** Without the fog settings (defaults: all 1). */
        public Params(double crossingDays, double elevationScale, int systemsMin, int systemsMax, boolean sources) {
            this(crossingDays, elevationScale, systemsMin, systemsMax, sources, 1, 1, 1);
        }
    }

    /** A drifting high or low: centre (unit vector), peak anomaly (hPa), radius (rad), age and life (h). */
    public static final class System3 {
        public double x, y, z, amp, radius, age, life;
        public int id;
        /** its fronts (lows only, see Fronts): bit 1 cold, bit 2 warm; whether it ever got them; their contrast (deg C), bearings (deg), length and occlusion (rad) */
        public int fronts;
        public boolean frontsDone;
        public double frontContrast, coldBearing, warmBearing, frontLength, occlusion;
        /** Made by pressurizers (Pressurizers): its key (0 = a natural system), and the depth (hPa) its amp is easing toward; it stays where they are. */
        public int anchor;
        public double target;
        public System3 copy() {
            System3 s = new System3(); s.x = x; s.y = y; s.z = z; s.amp = amp; s.radius = radius; s.age = age; s.life = life;
            s.id = id; s.fronts = fronts; s.frontsDone = frontsDone; s.frontContrast = frontContrast; s.coldBearing = coldBearing;
            s.warmBearing = warmBearing; s.frontLength = frontLength; s.occlusion = occlusion;
            s.anchor = anchor; s.target = target;
            return s;
        }
        /** 0 -> 1 over the first 30% of its life, back to 0 over the last 30%. */
        public double strength() {
            if (anchor != 0) return 1; // a pressurizer system: amp itself is how deep it is now
            double f = age / life;
            if (f < 0.3) return smooth(f / 0.3);
            if (f > 0.7) return smooth((1 - f) / 0.3);
            return 1;
        }
    }

    /** Forced weather: kind, centre (unit), radius (rad), hours left; id ties it to the server's list. */
    public static final class Forced {
        public int id;
        public String kind; // rain, storm, snow, clear, fog_radiation, fog_advection, fog_frontal (fog = radiation)
        public double x, y, z, radius, hoursLeft;
        public Forced copy() { Forced f = new Forced(); f.id = id; f.kind = kind; f.x = x; f.y = y; f.z = z; f.radius = radius; f.hoursLeft = hoursLeft; return f; }
    }

    /** Per-cell fixed inputs: height above sea level (blocks; < 0 = sea floor), sea (1) or land (0). */
    public record Statics(float[] elevation, float[] sea) {}

    /** The changing state. */
    public static final class State {
        public double time; // weather hours
        public long seed;
        public float[] t, q, c, p, wx, wy, wz, precip, thunder;
        /** surface (ground or sea-surface) temperature, deg C */
        public float[] ts;
        /** fog of each kind, 0..1: radiation, advection, frontal */
        public float[] fogR, fogA, fogF;
        public final List<System3> systems = new ArrayList<>();
        public final List<Forced> forced = new ArrayList<>();
        /** fronts not hanging from a low (stationary ones, forced ones) and squall lines; ids for systems, fronts and squalls */
        public final List<Fronts.Front> freeFronts = new ArrayList<>();
        public final List<Fronts.Squall> squalls = new ArrayList<>();
        public int nextId = 1;

        /** Every front now: the free ones and those of the lows. */
        public List<Fronts.Front> allFronts() {
            List<Fronts.Front> out = new ArrayList<>(freeFronts);
            for (System3 x : systems) out.addAll(Fronts.ofSystem(x));
            return out;
        }

        public State(int cells) {
            t = new float[cells]; q = new float[cells]; c = new float[cells]; p = new float[cells];
            wx = new float[cells]; wy = new float[cells]; wz = new float[cells];
            precip = new float[cells]; thunder = new float[cells];
            ts = new float[cells]; fogR = new float[cells]; fogA = new float[cells]; fogF = new float[cells];
        }

        public State copy() {
            State s = new State(t.length);
            s.time = time; s.seed = seed;
            s.t = t.clone(); s.q = q.clone(); s.c = c.clone(); s.p = p.clone();
            s.wx = wx.clone(); s.wy = wy.clone(); s.wz = wz.clone(); s.precip = precip.clone(); s.thunder = thunder.clone();
            s.ts = ts.clone(); s.fogR = fogR.clone(); s.fogA = fogA.clone(); s.fogF = fogF.clone();
            for (System3 x : systems) s.systems.add(x.copy());
            for (Forced f : forced) s.forced.add(f.copy());
            for (Fronts.Front f : freeFronts) s.freeFronts.add(f.copy());
            for (Fronts.Squall q : squalls) s.squalls.add(q.copy());
            s.nextId = nextId;
            return s;
        }

        /** A checksum of the saved fields (persistence check). */
        public long hash() {
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(8);
            b.putDouble(0, time); crc.update(b.array());
            for (float[] a : new float[][]{t, q, c, p, ts, fogR, fogA, fogF}) for (float v : a) { b.putFloat(0, v); crc.update(b.array(), 0, 4); }
            return crc.getValue() ^ ((long) systems.size() << 40) ^ ((long) freeFronts.size() << 48) ^ ((long) squalls.size() << 54);
        }
    }

    // ------------------------------------------------------------------ physics constants

    private static final double SEA_TAU = 36, LAND_TAU = 4;      // h
    private static final double SEA_SWING = 3, LAND_SWING = 18;  // deg C, day/night
    private static final double LAPSE = 6.5;                      // deg C per km
    private static final double KG = 0.0021, KF_SEA = 0.25, KF_LAND = 0.5; // pressure wind
    private static final double EVAP_SEA = 0.2, EVAP_LAND = 0.02; // per h
    private static final double EVAP_RH = 0.88;                    // humidity evaporation works toward
    private static final double LIFT_RH = 0.5;                     // rising air condenses from this far below saturation
    private static final double C0 = 0.15, KP = 1.5;               // rain-out threshold (g/kg), rate (per h)

    public static double saturation(double tC) { // g/kg near the surface (Magnus formula, within its range)
        double t = clamp(tC, -60, 60);
        return 3.8 * Math.exp(17.27 * t / (t + 237.3));
    }

    /** Dewpoint (deg C) of air holding q g/kg: the temperature at which q would saturate (inverse of saturation). */
    public static double dewpoint(double q) {
        double g = Math.log(Math.max(1e-4, q) / 3.8);
        return clamp(237.3 * g / (17.27 - g), -60, 60);
    }

    /** The steering flow's speed (rad/h) where its profile is 1: a quarter turn in crossingDays. */
    public static double steering(Params prm) { return (Math.PI / 2) / (24.0 * prm.crossingDays()); }

    /** Daily-mean share of the Sun overhead at latitude sinLat for declination sinDec (0..1/pi). */
    static double dailyMean(double sinLat, double sinDec) {
        double cl = Math.sqrt(Math.max(0, 1 - sinLat * sinLat)), cd = Math.sqrt(Math.max(0, 1 - sinDec * sinDec));
        double x = -(sinLat * sinDec) / Math.max(1e-9, cl * cd);
        double h0 = x >= 1 ? 0 : x <= -1 ? Math.PI : Math.acos(x);
        return (h0 * sinLat * sinDec + cl * cd * Math.sin(h0)) / Math.PI;
    }

    /** The temperature this cell tends to over a day (no day/night swing, no cloud). */
    public static double climate(CubeGrid g, Statics st, Params prm, int k, double sinDec) {
        double q = dailyMean(g.cy[k], sinDec);
        double elev = Math.max(0, st.elevation()[k]);
        return -35 + 200 * q - LAPSE * elev * prm.elevationScale() / 1000.0;
    }

    /** A fresh state: temperatures at their climate, humid air, a few systems. */
    public static State initial(CubeGrid g, Statics st, double[] sun, Params prm, long seed) {
        State s = new State(g.cells);
        s.seed = seed;
        for (int k = 0; k < g.cells; k++) {
            s.t[k] = (float) climate(g, st, prm, k, sun[1]);
            s.q[k] = (float) (0.6 * saturation(s.t[k]));
            s.ts[k] = s.t[k];
        }
        SplittableRandom r = new SplittableRandom(seed);
        while (s.systems.size() < prm.systemsMin()) { System3 x = spawn(r, true); x.id = s.nextId++; s.systems.add(x); }
        for (System3 x : s.systems) x.age = r.nextDouble() * x.life * 0.6;
        return s;
    }

    private static System3 spawn(SplittableRandom r, boolean any) {
        System3 x = new System3();
        boolean low = r.nextDouble() < 0.6;
        double lat = Math.toRadians((low ? 20 + r.nextDouble() * 45 : 15 + r.nextDouble() * 30)) * (r.nextBoolean() ? 1 : -1);
        double lon = r.nextDouble() * 2 * Math.PI;
        x.x = Math.cos(lat) * Math.cos(lon); x.y = Math.sin(lat); x.z = Math.cos(lat) * Math.sin(lon);
        x.amp = low ? -(10 + r.nextDouble() * 12) : 6 + r.nextDouble() * 8;
        x.radius = 0.22 + r.nextDouble() * 0.16;
        x.life = 24 + r.nextDouble() * 36;
        x.age = 0;
        return x;
    }

    /** Zonal steering profile: -1 trades (westward) at the equator, +1 westerlies near 60 deg, back toward 0 at the poles. */
    static double profile(double sinLat) {
        double lat = Math.asin(Math.max(-1, Math.min(1, sinLat)));
        return -Math.cos(3 * lat);
    }

    // ------------------------------------------------------------------ step

    /**
     * Advances s (in place: give it a copy) by dt weather hours, with the Sun at unit body-fixed
     * direction sun (as at the end of the step). Fills the work arrays it needs itself.
     */
    public static void step(CubeGrid g, Statics st, State s, double[] sun, double dt, Params prm) {
        step(g, st, s, sun, dt, prm, null);
    }

    static void step(CubeGrid g, Statics st, State s, double[] sun, double dt, Params prm, Terrain terrain) {
        int n = g.cells;
        SplittableRandom rng = new SplittableRandom(s.seed);
        s.seed = rng.nextLong();
        double u = steering(prm);
        float[] elev = st.elevation(), sea = st.sea();

        // 1. weather systems: age, drift with the steering flow (plus a little poleward for lows), spawn
        for (System3 x : s.systems) {
            if (x.anchor != 0) { // a pressurizer system: stays put; deepens toward its target over ~1 h, fills over ~1.5 h
                double tau = Math.abs(x.target) > Math.abs(x.amp) && x.target * x.amp >= 0 ? 1.0 : 1.5;
                x.amp += (x.target - x.amp) * (1 - Math.exp(-dt / tau));
                x.age = Math.min(x.age + dt, 0.2 * x.life);
                continue;
            }
            x.age += dt;
            double sinLat = x.y, cosLat = Math.max(0.3, Math.sqrt(Math.max(0, 1 - sinLat * sinLat)));
            double zonal = u * profile(sinLat) * dt / cosLat; // turn about the spin axis (+Y)
            double c = Math.cos(zonal), sn = Math.sin(zonal);
            double nx = c * x.x - sn * x.z, nz = sn * x.x + c * x.z; // east = p x Y: +angle about +Y moves -x..+z
            x.x = nx; x.z = nz;
            if (x.amp < 0) { // lows drift poleward a little
                double pole = Math.signum(sinLat) * 0.15 * u * dt;
                double ny = Math.max(-0.95, Math.min(0.95, x.y + pole));
                double scale = Math.sqrt(Math.max(1e-9, 1 - ny * ny) / Math.max(1e-9, x.x * x.x + x.z * x.z));
                x.y = ny; x.x *= scale; x.z *= scale;
            }
        }
        s.systems.removeIf(x -> x.anchor == 0 ? x.age >= x.life : x.target == 0 && Math.abs(x.amp) < 0.3);
        int natural = 0;
        for (System3 x : s.systems) if (x.anchor == 0) natural++;
        while (natural < prm.systemsMin()) { System3 x = spawn(rng, true); x.id = s.nextId++; s.systems.add(x); natural++; }
        if (natural < prm.systemsMax() && rng.nextDouble() < 0.06 * dt) { System3 x = spawn(rng, true); x.id = s.nextId++; s.systems.add(x); }
        for (System3 x : s.systems) if (x.id == 0) x.id = s.nextId++; // (older saves)

        // 1b. fronts and squall lines (Fronts): evolve the lows' fronts, move the free ones, form new ones
        fronts(g, st, s, rng, sun, dt, prm);

        // 2. pressure: systems + heat lows
        double sinDec = sun[1];
        // Pressure falls to zero at three radii. Reject distant cells before acos.
        int count = s.systems.size();
        double[] cutoff = new double[count], amplitude = new double[count];
        for (int i = 0; i < count; i++) {
            System3 x = s.systems.get(i);
            cutoff[i] = Math.cos(Math.min(Math.PI, 3 * x.radius)) - 1e-12;
            amplitude[i] = x.amp * x.strength();
        }
        double[] clim = new double[n];
        for (int k = 0; k < n; k++) {
            clim[k] = climate(g, st, prm, k, sinDec);
            double pk = 0;
            for (int i = 0; i < count; i++) {
                System3 x = s.systems.get(i);
                double d = g.cx[k] * x.x + g.cy[k] * x.y + g.cz[k] * x.z;
                if (d < cutoff[i]) continue;
                double a = Math.acos(Math.max(-1, Math.min(1, d))) / x.radius;
                if (a < 3) pk += amplitude[i] * Math.exp(-a * a);
            }
            s.p[k] = (float) pk;
        }
        // heat lows: from the warm anomaly averaged over the cell's neighbourhood (grid-scale steps
        // between land and sea cells otherwise feed back into strong winds)
        for (int k = 0; k < n; k++) {
            double sum = 0, wsum = 0;
            for (int t9 = 0; t9 < 9; t9++) {
                int m = g.near[k * 9 + t9];
                if (m < 0) continue;
                sum += (s.t[m] - clim[m]) * (1 - 0.6 * sea[m]);
                wsum += 1;
            }
            s.p[k] += (float) (-0.15 * clamp(sum / wsum, -15, 15));
        }

        // what the fronts and squall lines do this step
        Fronts.Effects fe = new Fronts.Effects(n);
        for (Fronts.Front f : s.allFronts()) Fronts.addFront(g, f, fe, u);
        for (Fronts.Squall q : s.squalls) Fronts.addSquall(g, q, fe);

        // 3. wind: steering + turn round the pressure centres + friction down the gradient
        double[] p = toD(s.p), gx = new double[n], gy = new double[n], gz = new double[n];
        g.gradient(p, gx, gy, gz);
        double[] wx = new double[n], wy = new double[n], wz = new double[n];
        for (int k = 0; k < n; k++) {
            double px = g.cx[k], py = g.cy[k], pz = g.cz[k];
            // east = p x Y
            double ex = -pz, ez = px, el = Math.sqrt(ex * ex + ez * ez);
            double sx = 0, sz = 0;
            if (el > 1e-6) { double v = u * profile(py) / el; sx = ex * v; sz = ez * v; }
            double f = Math.signum(py) * Math.min(1.0, Math.abs(py) / 0.25);
            // n x grad p (counter-clockwise round lows in the north)
            double cxg = py * gz[k] - pz * gy[k], cyg = pz * gx[k] - px * gz[k], czg = px * gy[k] - py * gx[k];
            double kf = KG * (KF_SEA + (KF_LAND - KF_SEA) * (1 - sea[k]));
            wx[k] = sx + KG * f * cxg - kf * gx[k] + fe.wx[k];
            wy[k] = KG * f * cyg - kf * gy[k] + fe.wy[k];
            wz[k] = sz + KG * f * czg - kf * gz[k] + fe.wz[k];
            double sp = Math.sqrt(wx[k] * wx[k] + wy[k] * wy[k] + wz[k] * wz[k]), cap = 3 * u;
            if (sp > cap) { wx[k] *= cap / sp; wy[k] *= cap / sp; wz[k] *= cap / sp; }
        }
        for (int k = 0; k < n; k++) { s.wx[k] = (float) wx[k]; s.wy[k] = (float) wy[k]; s.wz[k] = (float) wz[k]; }

        // 4. transport with the wind. Humidity and cloud water are amounts of water: moved
        // conservatively (flux form), so they gather where the winds converge (moisture convergence,
        // rained out below). Temperature is a property of the air, not an amount: moved in advective
        // form (Nov 29: the flux form piled heat up in converging winds, 800 C within 5 hours).
        double[] t = toD(s.t), q = toD(s.q), c = toD(s.c);
        double[] div = new double[n];
        g.divergence(wx, wy, wz, div);
        // temperature: semi-Lagrangian (each cell takes the temperature where its air was dt ago,
        // back along the wind on the great circle; stable at any step; the T div w correction to
        // the flux form was not, in strong convergence)
        // All four fields drift from the same point. Compute the nine weights once per cell.
        int[] cells = new int[9];
        double[] weights = new double[9];
        double[] fR = toD(s.fogR), fA = toD(s.fogA), fF = toD(s.fogF);
        for (int k = 0; k < n; k++) {
            double sp = Math.sqrt(wx[k] * wx[k] + wy[k] * wy[k] + wz[k] * wz[k]);
            if (sp < 1e-12) continue;
            double a = sp * dt, cs = Math.cos(a), sn = Math.sin(a);
            var from = new com.spacemod.planet.CubeSphere.V3(g.cx[k] * cs - wx[k] / sp * sn, g.cy[k] * cs - wy[k] / sp * sn, g.cz[k] * cs - wz[k] / sp * sn);
            int samples = g.weights(from, cells, weights);
            double temp = 0, radiation = 0, advection = 0, frontal = 0;
            for (int j = 0; j < samples; j++) {
                int cell = cells[j];
                double weight = weights[j];
                temp += weight * s.t[cell];
                radiation += weight * s.fogR[cell];
                advection += weight * s.fogA[cell];
                frontal += weight * s.fogF[cell];
            }
            t[k] = temp;
            fR[k] = radiation;
            fA[k] = advection;
            fF[k] = frontal;
        }
        for (int k = 0; k < n; k++) { s.fogR[k] = (float) fR[k]; s.fogA[k] = (float) fA[k]; s.fogF[k] = (float) fF[k]; }
        g.advect(q, wx, wy, wz, dt);
        g.advect(c, wx, wy, wz, dt);

        // forced weather drifts with the wind at its centre
        for (Forced fz : s.forced) {
            double[] w = g.sampleVector(wx, wy, wz, new com.spacemod.planet.CubeSphere.V3(fz.x, fz.y, fz.z));
            double sp = Math.sqrt(w[0] * w[0] + w[1] * w[1] + w[2] * w[2]);
            if (sp > 1e-12) {
                double ang = sp * dt, ux = w[0] / sp, uy = w[1] / sp, uz = w[2] / sp;
                double nx = fz.x * Math.cos(ang) + ux * Math.sin(ang), ny = fz.y * Math.cos(ang) + uy * Math.sin(ang), nz = fz.z * Math.cos(ang) + uz * Math.sin(ang);
                double l = Math.sqrt(nx * nx + ny * ny + nz * nz);
                fz.x = nx / l; fz.y = ny / l; fz.z = nz / l;
            }
            fz.hoursLeft -= dt;
        }
        s.forced.removeIf(f -> f.hoursLeft <= 0);

        if (!prm.sources()) {
            store(s, t, q, c);
            s.time += dt;
            return;
        }

        // 5. heating, moisture, cloud, rain
        if (terrain == null) terrain = terrain(g, st);
        double[] egx = terrain.egx, egy = terrain.egy, egz = terrain.egz;
        double[] coast = terrain.coast, valley = terrain.valley;
        double[] fog3 = new double[3];
        for (int k = 0; k < n; k++) {
            double px = g.cx[k], py = g.cy[k], pz = g.cz[k];
            double cosZ = Math.max(0, px * sun[0] + py * sun[1] + pz * sun[2]);
            double mean = dailyMean(py, sinDec);
            double swing = SEA_SWING + (LAND_SWING - SEA_SWING) * (1 - sea[k]);
            double cloudFrac = Math.min(1, c[k] / 1.0);
            // (fronts: the air masses either side; pulled in within about 3 hours near a front)
            double teq = clim[k] + swing * (cosZ - mean) - 6 * cloudFrac * cosZ + fe.dT[k];
            double tau = SEA_TAU + (LAND_TAU - SEA_TAU) * (1 - sea[k]);
            if (Math.abs(fe.dT[k]) > 0.2) tau = Math.min(tau, 0.5);
            t[k] += (teq - t[k]) * (1 - Math.exp(-dt / tau));

            double qs = saturation(t[k]);
            double speed = Math.sqrt(wx[k] * wx[k] + wy[k] * wy[k] + wz[k] * wz[k]);
            // evaporation toward about 80% humidity (the air over the sea is rarely saturated)
            double evap = (EVAP_SEA * sea[k] + EVAP_LAND * (1 - sea[k])) * Math.max(0, EVAP_RH * qs - q[k]) * (0.5 + speed / u);
            q[k] += evap * dt;
            // sinking air in highs dries out (warmed as it descends): toward 45% humidity over half a day
            if (s.p[k] > 0) q[k] -= Math.max(0, q[k] - 0.45 * qs) * clamp(s.p[k] / 10.0, 0, 1) * Math.min(1, dt / 12.0);
            // fronts: moist air on the warm side (and in squall lines), dry air behind
            if (fe.moist[k] != 0) q[k] += ((fe.moist[k] > 0 ? 0.92 : 0.5) * qs - q[k]) * Math.min(1, Math.abs(fe.moist[k])) * Math.min(1, dt / 3.0);
            // dew: on clear nights the ground colder than the dewpoint takes water out of the air
            if (sea[k] < 0.5 && s.ts[k] < dewpoint(q[k]))
                q[k] -= Math.max(0, q[k] - saturation(s.ts[k])) * (1 - Math.min(1, c[k])) * Math.min(1, dt / 8.0);

            // rising air: convergence, low pressure, wind up a slope, hot afternoons over land
            double conv = -div[k];
            double oro = (wx[k] * egx[k] + wy[k] * egy[k] + wz[k] * egz[k]); // blocks per hour up the slope
            double lift = clamp(6 * conv, -1, 1) + 0.6 * clamp(-s.p[k] / 20.0, -0.5, 1) + 0.6 * clamp(oro / 60.0, -0.5, 1)
                    + 0.6 * (1 - sea[k]) * Math.max(0, t[k] - 24) / 10.0 * cosZ * Math.min(1, q[k] / qs)
                    + fe.lift[k];
            double qsEff = qs * (1 - LIFT_RH * clamp(lift, 0, 1));
            if (q[k] > qsEff) {
                double cond = (q[k] - qsEff) * Math.min(1, dt / 0.3);
                q[k] -= cond; c[k] += cond;
            } else {
                double back = Math.min(c[k], (qsEff - q[k]) * Math.min(1, dt / 1.0));
                c[k] -= back; q[k] += back;
            }
            if (fe.storm[k] > 0.05) c[k] = Math.max(c[k], C0 + 1.0 * fe.storm[k]); // squall line storms
            // thunderstorms need all three (Nov 30): something lifting the air, an unstable column
            // (warm air at the surface under cooler air aloft) and moisture; any one missing, none
            double storms = convection(lift, t[k], clim[k], dewpoint(q[k]), q[k] / qs, s.p[k], fe.dT[k], cosZ, sea[k] > 0.5);
            if (storms > 0.25) c[k] = Math.max(c[k], C0 + 1.2 * storms); // towering cloud: it rains
            double rate = KP * Math.max(0, c[k] - C0) * (0.5 + clamp(lift, 0, 1));
            double out = Math.min(c[k], rate * dt);
            c[k] -= out;
            s.precip[k] = (float) (out / dt);
            s.thunder[k] = (float) (smooth((storms - 0.15) / 0.45) * clamp((s.precip[k] - 0.4) / 0.6, 0, 1));
            // squall lines: their own lift and instability, but no storm without moisture either
            if (fe.storm[k] > 0.05) s.thunder[k] = (float) Math.max(s.thunder[k], fe.storm[k] * clamp((t[k] - 8) / 8, 0, 1) * smooth((dewpoint(q[k]) - 8) / 8));

            // the surface, and fog
            Spot spot = new Spot(sea[k] > 0.5, coast[k], valley[k], t[k], dewpoint(q[k]), speed / u, Math.min(1, c[k] / 1.0),
                    cosZ, mean, clim[k], intensity(s.precip[k]), s.thunder[k]);
            s.ts[k] = (float) surfaceStep(spot, s.ts[k], dt);
            fog3[0] = s.fogR[k]; fog3[1] = s.fogA[k]; fog3[2] = s.fogF[k];
            fogStep(spot, s.ts[k], fog3, dt, prm);
            s.fogR[k] = (float) fog3[0]; s.fogA[k] = (float) fog3[1]; s.fogF[k] = (float) fog3[2];
        }

        // 6. forced weather on top
        for (Forced fz : s.forced) {
            for (int k = 0; k < n; k++) {
                double d = g.cx[k] * fz.x + g.cy[k] * fz.y + g.cz[k] * fz.z;
                double a = Math.acos(Math.max(-1, Math.min(1, d)));
                if (a >= fz.radius) continue;
                double fall = smooth(Math.min(1, (1 - a / fz.radius) / 0.35)); // full inside, soft rim
                double qs = saturation(t[k]);
                switch (fz.kind) {
                    case "clear" -> {
                        s.precip[k] *= (float) (1 - fall); s.thunder[k] *= (float) (1 - fall);
                        c[k] *= 1 - fall; q[k] = Math.min(q[k], q[k] * (1 - fall) + 0.6 * qs * fall);
                        s.fogR[k] *= (float) (1 - fall); s.fogA[k] *= (float) (1 - fall); s.fogF[k] *= (float) (1 - fall);
                    }
                    // fog of one kind, held while forced (afterwards its own rules clear it); the air
                    // is brought near saturation so the place reads as foggy, not as fog in dry air
                    case "fog", "fog_radiation", "fog_advection", "fog_frontal" -> {
                        double amount = clamp(prm.fogDensity(), 0, 1) * 0.95 * fall;
                        float[] field = fz.kind.equals("fog_advection") ? s.fogA : fz.kind.equals("fog_frontal") ? s.fogF : s.fogR;
                        field[k] = (float) Math.max(field[k], amount);
                        q[k] = Math.max(q[k], 0.97 * qs * fall + q[k] * (1 - fall));
                    }
                    default -> {
                        boolean storm = fz.kind.equals("storm");
                        if (fz.kind.equals("snow")) t[k] = Math.min(t[k], t[k] * (1 - fall) - 4 * fall);
                        double target = storm ? 3.0 : 1.5;
                        c[k] = Math.max(c[k], (C0 + 1.0) * fall);
                        q[k] = Math.max(q[k], qs * fall);
                        s.precip[k] = (float) Math.max(s.precip[k], target * fall);
                        if (storm) s.thunder[k] = (float) Math.max(s.thunder[k], fall);
                    }
                }
            }
        }
        store(s, t, q, c);
        s.time += dt;
    }

    /** Topography stays fixed throughout a forecast. */
    record Terrain(double[] egx, double[] egy, double[] egz, double[] valley, double[] coast) {}

    static Terrain terrain(CubeGrid g, Statics st) {
        int n = g.cells;
        float[] elev = st.elevation(), sea = st.sea();
        double[] egx = new double[n], egy = new double[n], egz = new double[n];
        g.gradient(toD(elev), egx, egy, egz);
        // where fog favours: hollows (lower than the cells round them) and coasts (sea, or land next to it)
        double[] valley = new double[n], coast = new double[n];
        for (int k = 0; k < n; k++) {
            double sum = 0; int cnt = 0; boolean wet = sea[k] > 0.5;
            for (int t9 = 0; t9 < 9; t9++) {
                int m = g.near[k * 9 + t9];
                if (m < 0 || m == k) continue;
                sum += Math.max(0, elev[m]); cnt++;
                if (sea[m] > 0.5) wet = true;
            }
            valley[k] = cnt == 0 ? 0 : smooth((sum / cnt - Math.max(0, elev[k])) / 12.0);
            coast[k] = wet ? 1 : 0;
        }
        return new Terrain(egx, egy, egz, valley, coast);
    }

    private static void store(State s, double[] t, double[] q, double[] c) {
        for (int k = 0; k < t.length; k++) {
            s.t[k] = (float) t[k];
            s.q[k] = (float) Math.max(0, q[k]);
            s.c[k] = (float) Math.max(0, c[k]);
        }
    }

    // ------------------------------------------------------------------ fronts

    /**
     * Fronts and squall lines over a step (see Fronts): the lows' fronts form (in enough
     * temperature contrast), swing, occlude and go; free fronts drift and advance and stationary
     * ones form along strong contrasts away from lows; squall lines form where it is moist,
     * unstable and converging (most often ahead of cold fronts), run and die away.
     */
    static void fronts(CubeGrid g, Statics st, State s, SplittableRandom rng, double[] sun, double dt, Params prm) {
        int n = g.cells;
        double u = steering(prm);
        double[] t = toD(s.t), gx = new double[n], gy = new double[n], gz = new double[n];
        g.gradient(t, gx, gy, gz);
        double[] grad = new double[n];
        for (int k = 0; k < n; k++) grad[k] = Math.sqrt(gx[k] * gx[k] + gy[k] * gy[k] + gz[k] * gz[k]); // deg C per radian
        // lows' fronts
        for (System3 x : s.systems) {
            var c = new com.spacemod.planet.CubeSphere.V3(x.x, x.y, x.z);
            double contrast = g.sample(grad, c) * 2 * x.radius;
            Fronts.evolve(x, contrast, rng, dt);
        }
        // free fronts: drift with the wind at their middle, advance by kind, age out
        for (Fronts.Front f : s.freeFronts) {
            double[] w = g.sampleVector(toD(s.wx), toD(s.wy), toD(s.wz), f.point(f.count() / 2));
            Fronts.move(f, w, dt);
        }
        s.freeFronts.removeIf(f -> f.age >= f.life);
        // stationary fronts form now and then along a strong contrast with no low near
        boolean tryStationary = s.freeFronts.size() < 3 && rng.nextDouble() < 0.08 * dt;
        for (int attempt = 0; tryStationary && attempt < 16; attempt++) {
            int k = rng.nextInt(n);
            double lat = Math.toDegrees(Math.asin(clamp(g.cy[k], -1, 1)));
            double contrast = grad[k] * 4 * Fronts.WIDTH;
            boolean lowNear = false;
            for (System3 x : s.systems) if (x.amp < 0 && g.cx[k] * x.x + g.cy[k] * x.y + g.cz[k] * x.z > Math.cos(x.radius * 1.5)) lowNear = true;
            if (!lowNear && Math.abs(lat) > 22 && Math.abs(lat) < 62 && contrast > 3.5) {
                var c = new com.spacemod.planet.CubeSphere.V3(g.cx[k], g.cy[k], g.cz[k]);
                var e = Fronts.east(c); var nn = Fronts.north(c);
                double ge = gx[k] * e.x() + gy[k] * e.y() + gz[k] * e.z(), gn = gx[k] * nn.x() + gy[k] * nn.y() + gz[k] * nn.z();
                double along = Math.toDegrees(Math.atan2(ge, gn)) + 90; // along the isotherms
                Fronts.Front f = new Fronts.Front();
                f.id = s.nextId++; f.kind = Fronts.STATIONARY; f.contrast = Math.min(10, contrast);
                f.life = 24 + rng.nextDouble() * 24; f.age = 0;
                // through the cell, along the isotherms; the cold side where it is colder (against the gradient)
                double warmBearing = Math.toDegrees(Math.atan2(ge, gn));
                Fronts.Front made = Fronts.free(Fronts.STATIONARY, c, warmBearing + 180, 0.36, Math.min(10, contrast), f.life, f.id, u);
                f.pts = made.pts;
                f.coldSign = made.coldSign;
                s.freeFronts.add(f);
                break;
            }
        }
        // squall lines: run, weaken over stable air, go
        double[] q = toD(s.q);
        for (Fronts.Squall sq : s.squalls) {
            var mid = new com.spacemod.planet.CubeSphere.V3(sq.pts[3 * (sq.pts.length / 6)], sq.pts[3 * (sq.pts.length / 6) + 1], sq.pts[3 * (sq.pts.length / 6) + 2]);
            int k = g.cellOf(mid);
            double cosZ = Math.max(0, g.cx[k] * sun[0] + g.cy[k] * sun[1] + g.cz[k] * sun[2]);
            Fronts.advance(sq, Fronts.instability(s.t[k], dewpoint(q[k]), cosZ, st.sea()[k] > 0.5), dt);
        }
        s.squalls.removeIf(sq -> sq.age > 1 && sq.intensity < 0.03);
        // new squall lines ahead of strong cold fronts, where the warm sector is moist and unstable
        if (s.squalls.size() < 3) {
            for (Fronts.Front f : s.allFronts()) {
                if (f.kind != Fronts.COLD || f.strength() < 4) continue;
                var mid = f.point(f.count() / 2);
                double[] d = Fronts.distance(f, mid);
                var toWarm = new com.spacemod.planet.CubeSphere.V3(-d[2], -d[3], -d[4]);
                var warm = mid.scale(Math.cos(2 * Fronts.WIDTH)).add(toWarm.scale(Math.sin(2 * Fronts.WIDTH))).normalize();
                int k = g.cellOf(warm);
                double cosZ = Math.max(0, g.cx[k] * sun[0] + g.cy[k] * sun[1] + g.cz[k] * sun[2]);
                double inst = Fronts.instability(s.t[k], dewpoint(q[k]), cosZ, st.sea()[k] > 0.5);
                boolean busy = false;
                for (Fronts.Squall sq : s.squalls) if (new com.spacemod.planet.CubeSphere.V3(sq.pts[0], sq.pts[1], sq.pts[2]).dot(warm) > Math.cos(0.3)) busy = true;
                double chance = Fronts.squallChance(inst, f.strength());
                if (!busy && chance > 0 && rng.nextDouble() < chance * dt)
                    s.squalls.add(Fronts.aheadOf(f, 2 * Fronts.WIDTH, 1.6 * u, 3 + rng.nextDouble() * 5, s.nextId++));
            }
        }
    }

    // ------------------------------------------------------------------ surface and fog

    /**
     * One place's inputs to the surface temperature and fog rules for a step: over sea or land,
     * how coastal (0..1: sea or next to it), how much of a hollow (0..1: lower than its
     * surroundings), air temperature and dewpoint (deg C), wind as a share of the steering speed,
     * cloud (0..1), the Sun's height (cos of the zenith angle) and its daily mean, the place's
     * climate temperature, rain intensity (0..1) and thunder (0..1).
     */
    public record Spot(boolean sea, double coast, double valley, double t, double td, double speed, double cloud,
                       double cosZ, double mean, double clim, double rain, double thunder) {}

    /**
     * The surface temperature after dt hours. The sea surface follows its climate slowly, with
     * no day/night swing. Ground warms in the sun and cools at night, most under a clear sky
     * (losing heat to space), and is cooled by rain; it answers in about an hour and a half.
     */
    public static double surfaceStep(Spot s, double ts, double dt) {
        if (s.sea()) return ts + (s.clim() - ts) * (1 - Math.exp(-dt / 240));
        double cl = clamp(s.cloud(), 0, 1);
        double eq = s.clim() + 1.4 * LAND_SWING * (s.cosZ() - s.mean()) * (1 - 0.6 * cl)
                - 3 * (1 - cl) * (s.cosZ() <= 0.02 ? 1 : 0) - 2.5 * clamp(s.rain(), 0, 1);
        return ts + (eq - ts) * (1 - Math.exp(-dt / 1.5));
    }

    /**
     * Advances one place's three fogs (fog = {radiation, advection, frontal}, 0..1) by dt hours.
     * Each forms and clears by its own rules:
     * <ul>
     * <li>radiation: clear, calm, humid nights over land, when the ground cools to near the
     *     dewpoint; more in hollows. Thins gradually once the sun heats the ground (thick fog takes
     *     longer), or when wind mixes it or the air dries. Never over the sea.</li>
     * <li>advection: humid air moving over a surface at or below its dewpoint (a cold sea, coasts),
     *     in a moderate breeze. Lasts through the day while the surface stays cold; clears when the
     *     surface warms past the dewpoint, the wind is strong or the air dries.</li>
     * <li>frontal: steady (not showery) rain into nearly saturated air over a cooler surface.
     *     Rain alone makes none; clears when the rain stops or the air dries.</li>
     * </ul>
     * fogFrequency scales how readily fog forms, fogDensity caps how thick it gets.
     */
    public static void fogStep(Spot s, double ts, double[] fog, double dt, Params prm) {
        double td = s.td(), spreadA = s.t() - td, spreadS = ts - td;
        double sunUp = smooth(s.cosZ() / 0.25);
        double calm = 1 - smooth((s.speed() - 0.4) / 0.6);
        double cl = clamp(s.cloud(), 0, 1);
        double freq = Math.max(0, prm.fogFrequency()), max = clamp(prm.fogDensity(), 0, 1);
        // radiation
        double r = fog[0];
        if (!s.sea()) {
            double form = calm * (1 - cl) * smooth((1.0 - spreadS) / 1.5) * smooth((3.0 - spreadA) / 2.0) * (1 - sunUp) * (0.35 + 0.65 * s.valley()) * freq;
            r += form * Math.max(0, max - r) * Math.min(1, dt / 1.2);
        }
        double burn = sunUp * (0.25 + 0.75 * clamp(s.cosZ(), 0, 1)) / (1.0 + 1.5 * r);
        double rMix = (1 - calm) / 0.7, rDry = smooth((spreadS - 2) / 3), rSea = s.sea() ? 2 : 0;
        r -= r * Math.min(1, (burn + rMix + rDry + rSea) * dt);
        // advection
        double a = fog[1];
        // (the air must really be moving across, and not raining: then it is frontal fog's case)
        double breeze = smooth((s.speed() - 0.25) / 0.35) * (1 - smooth((s.speed() - 2.0) / 1.0));
        double cold = smooth((td - ts) / 1.5) * smooth((s.t() - ts - 1.5) / 2) * smooth((1.5 - spreadA) / 1.5) * (1 - smooth(s.rain() / 0.2));
        a += cold * breeze * (0.25 + 0.75 * clamp(s.coast(), 0, 1)) * freq * Math.max(0, max - a) * Math.min(1, dt / 2.0);
        double aWarm = smooth((ts - td - 1) / 2) / 1.5, aWind = smooth((s.speed() - 2.5) / 1.0), aDry = smooth((spreadA - 4) / 3);
        a -= a * Math.min(1, (aWarm + aWind + aDry) * dt);
        // frontal
        double f = fog[2];
        double steady = smooth(s.rain() / 0.15) * (1 - smooth((s.rain() - 0.8) / 0.2)) * (1 - clamp(s.thunder() * 2, 0, 1));
        double formF = steady * smooth((1.2 - spreadA) / 1.2) * smooth((s.t() - ts) / 1.5) * (1 - smooth((s.speed() - 1.5) / 1.0)) * freq;
        f += formF * Math.max(0, max - f) * Math.min(1, dt / 2.0);
        double fStop = (1 - smooth(s.rain() / 0.1)) / 1.5, fDry = smooth((spreadA - 2) / 2);
        f -= f * Math.min(1, (fStop + fDry) * dt);
        fog[0] = clamp(r, 0, 1);
        fog[1] = clamp(a, 0, 1);
        fog[2] = clamp(f, 0, 1);
    }

    /** How deep a fog is (blocks above the ground): radiation fog is shallow, advection deeper, frontal deepest. */
    public static double fogDepth(int kind, double amount, double thickness) {
        double d = switch (kind) {
            case 0 -> 6 + 22 * amount;
            case 1 -> 14 + 36 * amount;
            default -> 24 + 46 * amount;
        };
        return d * Math.max(0.1, thickness);
    }

    // ------------------------------------------------------------------ helpers

    static double[] toD(float[] a) { double[] d = new double[a.length]; for (int i = 0; i < a.length; i++) d[i] = a[i]; return d; }
    static double clamp(double v, double lo, double hi) { return v < lo ? lo : v > hi ? hi : v; }
    static double smooth(double x) { x = clamp(x, 0, 1); return x * x * (3 - 2 * x); }

    /** Rain intensity 0..1 from a precipitation rate (1.5 g/kg/h = heavy). */
    /**
     * How strongly the air can build thunderstorms (0..1): the product of the three ingredients, so
     * a storm needs every one of them.
     * <ul>
     * <li><b>lift</b> (fronts, converging winds, lows, wind up a slope, hot afternoons): 0 to full at 0.6;</li>
     * <li><b>instability</b>: warm air at the surface under cooler air aloft. Aloft follows the
     *     place's usual temperature (it doesn't feel the day's heating), so the surface warmer than
     *     usual by 2-10 C makes the column unstable; cold air aloft in a deep low, and the warm sector
     *     of a front, add to it; under 5 C at the surface there is too little to work with;</li>
     * <li><b>moisture</b>: dewpoint 10-18 C (most of it), in air at least 40-70% saturated.</li>
     * </ul>
     */
    public static double convection(double lift, double t, double clim, double td, double rh, double p, double frontDT, double cosZ, boolean sea) {
        double l = clamp(lift / 0.6, 0, 1);
        double unstable = clamp(smooth((t - clim - 2) / 8) + 0.3 * clamp(-p / 20, 0, 1) + 0.4 * clamp(frontDT / 5, 0, 1), 0, 1)
                * smooth((t - 5) / 8) * (sea ? 0.7 : 1.0);
        double moist = smooth((td - 10) / 8) * smooth((rh - 0.4) / 0.3);
        return l * unstable * moist;
    }

    public static double intensity(double precip) { return clamp(precip / 1.5, 0, 1); }
}
