package com.spacemod.weather;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A surface observation the way a METAR reports it, for the Weather Radar: built from the weather
 * at the radar ({@link #of}), written as a METAR line ({@link #encode}) and spelled out in plain
 * words ({@link #decoded}). Units follow the planet: 1 block = 1 metre, so visibility is in blocks
 * (9999 = unlimited, 1,000 blocks or more) and cloud heights are above the ground in tens of
 * blocks (where a real METAR uses hundreds of feet). Time is the weather clock: day, hour and
 * minute of weather time.
 */
public final class Metar {
    private Metar() {}

    /** Everything observed. Wind (m/s) is the speed and the direction it blows FROM (deg, 0 = north). */
    public record Obs(String station, double hour, double windFrom, double windSpeed, double gust, double visibility,
                      double rain, double thunder, boolean snow, double fog, int fogKind, double cover, double baseAgl,
                      double topAgl, double groundY, double temp, double dewpoint, double qnh, double tendency,
                      double surfaceT, double fogTopY) {
        public double spread() { return temp - dewpoint; }

        public double humidity() { return Math.min(1, WeatherSim.saturation(dewpoint) / Math.max(1e-9, WeatherSim.saturation(temp))); }
    }

    /** Thresholds: rain intensity for light/moderate/heavy, thunder for a thunderstorm, fog for mist and fog. */
    public static final double RAIN = 0.15, MODERATE = 0.35, HEAVY = 0.7, THUNDER = 0.5, MIST = 0.1, FOG = 0.3;

    /** Sky cover from the cloud fraction: clear, few, scattered, broken, overcast. */
    public static String cover(double c) {
        return c < 0.1 ? "SKC" : c < 0.3 ? "FEW" : c < 0.55 ? "SCT" : c < 0.9 ? "BKN" : "OVC";
    }

    static String coverWords(String code) {
        return switch (code) {
            case "FEW" -> "a few clouds";
            case "SCT" -> "scattered clouds";
            case "BKN" -> "broken cloud";
            case "OVC" -> "overcast";
            default -> "clear sky";
        };
    }

    /** Present weather: intensity, thunderstorm, precipitation, fog or mist; "" for none. */
    public static String present(Obs o) {
        StringBuilder sb = new StringBuilder();
        if (o.rain() >= RAIN) {
            if (o.rain() < MODERATE) sb.append('-');
            else if (o.rain() >= HEAVY) sb.append('+');
            if (o.thunder() >= THUNDER) sb.append("TS");
            sb.append(o.snow() ? "SN" : "RA");
        } else if (o.thunder() >= THUNDER) sb.append("TS");
        if (o.fog() >= FOG && o.visibility() < 1000) sb.append(sb.length() > 0 ? " " : "").append("FG");
        else if (o.fog() >= MIST) sb.append(sb.length() > 0 ? " " : "").append("BR");
        return sb.toString();
    }

    /** The METAR line. */
    public static String encode(Obs o) {
        List<String> p = new ArrayList<>();
        p.add("METAR");
        p.add(o.station());
        int day = (int) Math.floor(o.hour() / 24) % 31 + 1;
        double h = ((o.hour() % 24) + 24) % 24;
        int hh = (int) Math.floor(h), mm = (int) Math.floor((h - hh) * 60);
        p.add(String.format(Locale.ROOT, "%02d%02d%02dZ", day, hh, mm));
        if (o.windSpeed() < 0.5) p.add("00000MPS");
        else {
            int dir = (int) (Math.round(o.windFrom() / 10.0) * 10) % 360;
            if (dir == 0) dir = 360;
            int sp = (int) Math.round(o.windSpeed());
            String gust = o.gust() >= sp + 5 ? String.format(Locale.ROOT, "G%02d", Math.round(o.gust())) : "";
            p.add(String.format(Locale.ROOT, "%03d%02d%sMPS", dir, Math.min(99, sp), gust));
        }
        p.add(o.visibility() >= Surface.CLEAR ? "9999" : String.format(Locale.ROOT, "%04d", Math.max(0, Math.min(9998, Math.round(o.visibility())))));
        String wx = present(o);
        if (!wx.isEmpty()) p.add(wx);
        if (o.fog() >= FOG && o.visibility() < 100) p.add(String.format(Locale.ROOT, "VV%03d", Math.max(0, Math.round((o.fogTopY() - o.groundY()) / 10))));
        else {
            String c = cover(o.cover());
            if (c.equals("SKC")) p.add("SKC");
            else p.add(String.format(Locale.ROOT, "%s%03d%s", c, Math.max(0, Math.min(999, Math.round(o.baseAgl() / 10))), o.thunder() >= THUNDER ? "CB" : ""));
        }
        p.add(temp(o.temp()) + "/" + temp(o.dewpoint()));
        p.add(String.format(Locale.ROOT, "Q%04d", Math.round(o.qnh())));
        StringBuilder rmk = new StringBuilder("RMK");
        if (!Double.isNaN(o.tendency())) rmk.append(String.format(Locale.ROOT, " PTND%s%.1f", o.tendency() >= 0 ? "+" : "", o.tendency()));
        rmk.append(String.format(Locale.ROOT, " SPRD%.1f", o.spread()));
        rmk.append(String.format(Locale.ROOT, " SFC%s", temp(o.surfaceT())));
        p.add(rmk.toString());
        return String.join(" ", p);
    }

    private static String temp(double t) {
        long r = Math.round(t);
        return r < 0 ? String.format(Locale.ROOT, "M%02d", -r) : String.format(Locale.ROOT, "%02d", r);
    }

    private static final String[] POINTS = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};

    /** The observation in plain words, one line per group. */
    public static List<String> decoded(Obs o, String where) {
        List<String> out = new ArrayList<>();
        int day = (int) Math.floor(o.hour() / 24) + 1;
        double h = ((o.hour() % 24) + 24) % 24;
        out.add(String.format("Station %s (%s), observed at weather hour %.1f: day %d, %02d:%02d weather time", o.station(), where, o.hour(), day,
                (int) Math.floor(h), (int) Math.floor((h - Math.floor(h)) * 60)));
        out.add(o.windSpeed() < 0.5 ? "Wind: calm"
                : String.format("Wind: from the %s (%03.0f deg) at %.1f m/s (%.0f knots)%s", POINTS[(int) Math.round(o.windFrom() / 45) % 8], o.windFrom(),
                o.windSpeed(), o.windSpeed() * 1.944, o.gust() >= o.windSpeed() + 5 ? String.format(", gusting %.0f m/s%s", o.gust(), o.thunder() >= THUNDER ? " in the storm" : "") : ""));
        out.add(o.visibility() >= Surface.CLEAR ? "Visibility: unlimited (1,000 blocks or more)"
                : String.format("Visibility: about %.0f blocks%s", o.visibility(), o.visibility() < 50 ? " (very poor)" : o.visibility() < 200 ? " (poor)" : ""));
        String wx = present(o);
        out.add("Weather: " + (wx.isEmpty() ? "nothing falling, no fog" : words(o)));
        String c = cover(o.cover());
        if (o.fog() >= FOG && o.visibility() < 100) out.add(String.format("Sky: hidden by fog (vertical visibility about %.0f blocks)", o.fogTopY() - o.groundY()));
        else if (c.equals("SKC")) out.add("Sky: clear");
        else out.add(String.format("Sky: %s (%.0f%% cover), base %.0f blocks above the ground (Y %.0f), tops about Y %.0f%s",
                coverWords(c), o.cover() * 100, o.baseAgl(), o.groundY() + o.baseAgl(), o.groundY() + o.topAgl(),
                o.thunder() >= THUNDER ? "; cumulonimbus (thunderstorm cloud)" : ""));
        double sp = o.spread();
        out.add(String.format("Temperature %.1f C, dewpoint %.1f C: spread %.1f C, humidity %.0f%%%s", o.temp(), o.dewpoint(), sp, o.humidity() * 100,
                sp < 1 ? " (saturated: fog or cloud at the ground)" : sp < 2.5 ? " (nearly saturated: fog likely)" : sp < 5 ? " (humid: low cloud)" : sp > 15 ? " (very dry)" : ""));
        out.add(String.format("Pressure %.0f hPa (%.2f inHg)%s", o.qnh(), o.qnh() * 0.02953,
                Double.isNaN(o.tendency()) ? "" : Math.abs(o.tendency()) < 0.3 ? ", steady over the last weather hour"
                        : String.format(", %s %.1f hPa over the last weather hour%s", o.tendency() > 0 ? "rising" : "falling", Math.abs(o.tendency()),
                        o.tendency() <= -1.5 ? " (falling fast: a low or a storm coming)" : o.tendency() >= 1.5 ? " (rising fast: clearing)" : "")));
        out.add(String.format("Remarks: ground %.1f C%s", o.surfaceT(), o.fog() >= MIST
                ? String.format("; %s fog %.0f%% up to Y %.0f", o.fogKind() == 2 ? "advection" : o.fogKind() == 3 ? "frontal" : "radiation", o.fog() * 100, o.fogTopY()) : ""));
        return out;
    }

    private static String words(Obs o) {
        List<String> w = new ArrayList<>();
        if (o.rain() >= RAIN) {
            String i = o.rain() < MODERATE ? "light " : o.rain() >= HEAVY ? "heavy " : "";
            w.add(i + (o.snow() ? "snow" : "rain") + (o.thunder() >= THUNDER ? " with a thunderstorm" : ""));
        } else if (o.thunder() >= THUNDER) w.add("thunderstorm");
        if (o.fog() >= FOG && o.visibility() < 1000) w.add("fog");
        else if (o.fog() >= MIST) w.add("mist");
        return String.join(", ", w);
    }

    // ------------------------------------------------------------------ reading a line back (the test)

    private static final Pattern WIND = Pattern.compile("^(\\d{3})(\\d{2})(?:G(\\d{2}))?MPS$");
    private static final Pattern SKY = Pattern.compile("^(SKC|FEW|SCT|BKN|OVC)(\\d{3})?(CB)?$|^VV(\\d{3})$");
    private static final Pattern TEMPS = Pattern.compile("^(M?\\d{2})/(M?\\d{2})$");

    /** The main groups read back from a METAR line: {wind dir, speed, visibility, cover code index, base (blocks), temp, dewpoint, qnh, thunder 0/1}. */
    public static double[] read(String line) {
        double[] r = {Double.NaN, Double.NaN, Double.NaN, -1, Double.NaN, Double.NaN, Double.NaN, Double.NaN, 0};
        String[] codes = {"SKC", "FEW", "SCT", "BKN", "OVC"};
        for (String g : line.split(" ")) {
            if (g.equals("RMK")) break;
            Matcher m = WIND.matcher(g);
            if (m.matches()) { r[0] = Integer.parseInt(m.group(1)); r[1] = Integer.parseInt(m.group(2)); continue; }
            if (g.matches("^\\d{4}$")) { r[2] = Integer.parseInt(g); continue; }
            m = SKY.matcher(g);
            if (m.matches()) {
                if (m.group(4) != null) { r[3] = 5; r[4] = Integer.parseInt(m.group(4)) * 10; continue; }
                for (int i = 0; i < codes.length; i++) if (codes[i].equals(m.group(1))) r[3] = i;
                if (m.group(2) != null) r[4] = Integer.parseInt(m.group(2)) * 10;
                if (m.group(3) != null) r[8] = 1;
                continue;
            }
            m = TEMPS.matcher(g);
            if (m.matches()) { r[5] = t(m.group(1)); r[6] = t(m.group(2)); continue; }
            if (g.matches("^Q\\d{4}$")) r[7] = Integer.parseInt(g.substring(1));
            if (g.contains("TS")) r[8] = 1;
        }
        return r;
    }

    private static double t(String s) {
        return s.startsWith("M") ? -Integer.parseInt(s.substring(1)) : Integer.parseInt(s);
    }
}
