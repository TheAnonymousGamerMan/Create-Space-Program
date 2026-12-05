package com.spacemod.weather;

import java.util.List;

/**
 * Made-up observations written as METAR lines and read back (/spacemod test metar): wind,
 * visibility, sky, temperature and dewpoint, pressure and thunder must survive the round trip, and
 * each case must be put into words.
 */
public final class MetarChecks {
    private MetarChecks() {}

    public static void run(List<String> lines, List<String> problems) {
        Metar.Obs[] cases = {
                new Metar.Obs("SMAA", 270.4, 0, 0.2, 0, Surface.CLEAR, 0, 0, false, 0, 0, 0.02, 120, 180, 64, 24.3, 9.1, 1021.4, 0.6, 27.0, 64),
                new Metar.Obs("SMAB", 31.95, 225, 6.4, 0, 640, 0.25, 0, false, 0.12, 1, 0.7, 45, 120, 70, 15.6, 13.2, 1008.2, -1.8, 14.0, 80),
                new Metar.Obs("SMAC", 100.5, 270, 11.8, 19, 110, 0.9, 0.85, false, 0, 0, 1.0, 30, 240, 66, 27.8, 22.4, 996.6, -3.1, 25.0, 66),
                new Metar.Obs("SMAD", 7.25, 10, 4.1, 0, 300, 0.5, 0, true, 0, 0, 0.95, 20, 90, 80, -6.4, -9.8, 1017.0, Double.NaN, -8.0, 80),
                new Metar.Obs("SMAE", 50.0, 90, 0.8, 0, 30, 0, 0, false, 0.95, 1, 0.3, 60, 100, 70, 6.2, 6.0, 1025.0, 0.0, 4.0, 98)};
        int bad = 0;
        for (Metar.Obs o : cases) {
            String line = Metar.encode(o);
            double[] r = Metar.read(line);
            String why = "";
            if (o.windSpeed() >= 0.5) {
                double dd = Math.abs(((r[0] - o.windFrom()) % 360 + 540) % 360 - 180);
                if (dd > 5 || Math.abs(r[1] - o.windSpeed()) > 0.5) why += " wind";
            } else if (r[1] != 0) why += " calm";
            double vis = o.visibility() >= Surface.CLEAR ? 9999 : o.visibility();
            if (Math.abs(r[2] - vis) > 0.5) why += " visibility";
            if (!(o.fog() >= Metar.FOG && o.visibility() < 100)) {
                String[] codes = {"SKC", "FEW", "SCT", "BKN", "OVC"};
                if (r[3] < 0 || !codes[(int) r[3]].equals(Metar.cover(o.cover()))) why += " sky";
                if (!Metar.cover(o.cover()).equals("SKC") && Math.abs(r[4] - o.baseAgl()) > 5) why += " base";
            } else if (r[3] != 5) why += " vertical-visibility";
            if (Math.abs(r[5] - o.temp()) > 0.5 || Math.abs(r[6] - o.dewpoint()) > 0.5) why += " temperatures";
            if (Math.abs(r[7] - o.qnh()) > 0.5) why += " pressure";
            if ((r[8] == 1) != (o.thunder() >= Metar.THUNDER)) why += " thunder";
            List<String> words = Metar.decoded(o, "test");
            if (words.size() < 8) why += " words";
            lines.add("  " + line + (why.isEmpty() ? "  (read back: same)" : "  (read back WRONG:" + why + ")"));
            lines.add("     " + words.get(3) + "; " + words.get(4) + "; " + words.get(5));
            if (!why.isEmpty()) bad++;
        }
        if (bad > 0) problems.add(bad + " METAR line(s) didn't read back the same");
        // the surface wind (SurfaceWind): light where the pressure is flat, stronger with the gradient, storm outflow and gusts on top
        double flat = SurfaceWind.speed(0, 0), usual = SurfaceWind.speed(1, 0), deep = SurfaceWind.speed(4, 0), storm = SurfaceWind.speed(1, 0.9);
        double gust = SurfaceWind.gust(storm, 0.9);
        lines.add(String.format("  surface wind: flat pressure %.1f m/s, a usual gradient %.1f, a deep low %.1f, in a thunderstorm %.1f gusting %.1f", flat, usual, deep, storm, gust));
        if (!(flat >= 1 && flat < usual && usual < deep && deep >= 10 && storm > usual && gust >= storm + 5)) problems.add("the surface wind doesn't grow with the pressure gradient and storms");
    }
}
