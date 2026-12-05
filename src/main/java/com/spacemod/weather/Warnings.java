package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

/**
 * Redstone weather warnings (W5), as the Weather Radar gives them. Each radar has one warning:
 * a hazard, a radius round the radar and a lead time. Its redstone output (to every side but the
 * shaft below; the comparator keeps reading the rain at the radar):
 * <ul>
 * <li><b>15</b>: the hazard is <i>observed now</i> within the radius;</li>
 * <li><b>1-14</b>: not observed, but <i>forecast</i> within the radius within the lead time:
 *     14 minus the whole weather hours until the first forecast time it shows up (so 14 within
 *     the next hour, 13 in 1-2 hours ... at least 1);</li>
 * <li><b>0</b>: neither (or the warning is off, or there is no weather here).</li>
 * </ul>
 * Lead time 0 means observations only. The output never flickers: it rises at once, and falls
 * only after the lower value has held for {@link Hold#HOLD_TICKS} ticks.
 */
public final class Warnings {
    private Warnings() {}

    /** What to warn about, each read from the weather of a grid cell. */
    public enum Hazard {
        OFF("off"), STORM("thunderstorm"), HEAVY_RAIN("heavy rain or snow"), PRECIPITATION("any rain or snow"), SNOW("snow"), FOG("fog (visibility under 150 blocks)");

        public final String label;

        Hazard(String label) { this.label = label; }

        public static Hazard of(int i) { return i >= 0 && i < values().length ? values()[i] : OFF; }
    }

    /** Thresholds (rain as intensity 0..1, thunder 0..1). */
    public static final double STORM_THUNDER = 0.5, STORM_RAIN = 0.15, HEAVY = 0.6, ANY = 0.15, FOG_VISIBILITY = 150;

    /** Radius steps (blocks) and lead time steps (weather hours) offered on the radar. */
    public static final int[] RADII = {0, 50, 100, 250, 500, 1000, 2000, 4000};
    public static final int[] LEADS = {0, 1, 2, 3, 6, 12, 24};

    /** Does the hazard hold in a cell of a state? */
    public static boolean in(Hazard h, WeatherSim.State s, int k) {
        double rain = WeatherSim.intensity(s.precip[k]);
        return switch (h) {
            case OFF -> false;
            case STORM -> s.thunder[k] >= STORM_THUNDER && rain >= STORM_RAIN;
            case HEAVY_RAIN -> rain >= HEAVY;
            case PRECIPITATION -> rain >= ANY;
            case SNOW -> rain >= ANY && s.t[k] < 0.5;
            case FOG -> { // fog itself, not heavy rain alone
                double fog = Math.max(s.fogR[k], Math.max(s.fogA[k], s.fogF[k]));
                yield fog >= 0.1 && Surface.visibility(fog, rain) < FOG_VISIBILITY;
            }
        };
    }

    /**
     * The nearest place (rad) within radius (rad) of at where the hazard holds, or NaN. Cells count
     * when their centre is within the radius plus half a cell (so a small radius still covers the
     * radar's own cell).
     */
    public static double nearest(Hazard h, CubeGrid g, WeatherSim.State s, V3 at, double radius) {
        if (h == Hazard.OFF) return Double.NaN;
        double reach = radius + 0.5 * g.h, best = Double.NaN;
        double cosReach = Math.cos(Math.min(Math.PI, reach));
        for (int k = 0; k < g.cells; k++) {
            double d = g.cx[k] * at.x() + g.cy[k] * at.y() + g.cz[k] * at.z();
            if (d < cosReach) continue;
            if (!in(h, s, k)) continue;
            double a = Math.acos(Math.max(-1, Math.min(1, d)));
            if (Double.isNaN(best) || a < best) best = a;
        }
        return best;
    }

    /** A warning's raw output now (before the hold) and why: 15 observed, 1-14 forecast, 0 none. */
    public record Reading(int strength, String why) {}

    public static Reading read(Hazard h, double radiusBlocks, double leadHours, CubeGrid g, WeatherSim.State live, Forecaster.Forecast fc, V3 at, double planetRadius) {
        if (h == Hazard.OFF) return new Reading(0, "warning off");
        double r = radiusBlocks / planetRadius;
        double near = nearest(h, g, live, at, r);
        if (!Double.isNaN(near)) return new Reading(15, String.format("%s observed now, %.0f blocks away", h.label, near * planetRadius));
        if (leadHours > 0 && fc != null) {
            for (Forecaster.Frame f : fc.frames()) {
                double until = f.time() - live.time;
                if (until <= 0) continue;
                if (until > leadHours + 1e-6) break;
                double d = nearest(h, g, f.state(), at, r);
                if (!Double.isNaN(d))
                    return new Reading(Math.max(1, 14 - (int) Math.floor(until)), String.format("%s forecast in about %.1f weather h (%.1f real min), forecast issued at weather hour %.1f",
                            h.label, until, until * 50 / 60, fc.issueTime()));
            }
            return new Reading(0, String.format("no %s observed or forecast within %.0f h", h.label, leadHours));
        }
        return new Reading(0, "no " + h.label + " observed" + (leadHours > 0 ? " (no forecast yet)" : ""));
    }

    /**
     * Keeps an output from flickering: it rises at once, and falls only once the lower value has
     * held for HOLD_TICKS (the lowest value seen over that time is what it falls to).
     */
    public static final class Hold {
        public static final int HOLD_TICKS = 200; // 10 real seconds
        public int out;
        private long lowerSince = -1;
        private int fallTo;

        /** The output for a new raw value at a game time. */
        public int update(int raw, long tick) {
            if (raw >= out) { out = raw; lowerSince = -1; return out; }
            if (lowerSince < 0) { lowerSince = tick; fallTo = raw; }
            fallTo = Math.max(fallTo, raw); // it falls only as far as every value over the hold allows
            if (tick - lowerSince >= HOLD_TICKS) { out = fallTo; lowerSince = -1; }
            return out;
        }
    }
}
