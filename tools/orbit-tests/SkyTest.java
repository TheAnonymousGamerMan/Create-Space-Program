import com.spacemod.orbit.*;
import com.spacemod.planet.*;
import com.spacemod.planet.CubeSphere.*;
public class SkyTest {
    static int fails = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "ok   " : "FAIL ") + what); if (!ok) fails++; }
    static Chart chartAt(Atlas a, double lat, double lon) {
        V3 v = CubeSphere.fromLatLon(lat, lon); Face f = a.sphere().faceOf(v);
        return Chart.at(a, a.sphere().x(f, v), a.sphere().z(f, v));
    }
    static SkyMath.Local at(Atlas a, double lat, double lon, double h, double t) {
        V3 v = CubeSphere.fromLatLon(lat, lon); Face f = a.sphere().faceOf(v);
        double x = a.sphere().x(f, v), z = a.sphere().z(f, v);
        Chart c = Chart.at(a, x, z);
        GlobeFrame.Axes ax = GlobeFrame.at(c, a.sphere(), x, z);
        return SkyMath.local(ax, h, a.circumference() / (2 * Math.PI), Celestial.sunBody(t), Celestial.moonBody(t));
    }
    public static void main(String[] args) {
        Atlas a = Atlas.of(4096); double R = 4096 / (2 * Math.PI);
        double t = 377.0; // arbitrary
        D3 sb = Celestial.sunBody(t);
        double subLat = Math.toDegrees(Math.asin(sb.y())), subLon = Math.toDegrees(Math.atan2(sb.z(), sb.x()));
        SkyMath.Local L;
        L = at(a, subLat, subLon, 0, t); check(Math.abs(Math.toDegrees(L.elevation()) - 90) < 0.01, String.format("subsolar point: elevation %.3f, solar time %.2f h", Math.toDegrees(L.elevation()), L.solarHours()));
        L = at(a, -subLat, subLon + 180, 0, t); check(Math.abs(Math.toDegrees(L.elevation()) + 90) < 0.01, String.format("opposite side: elevation %.3f, solar time %.2f h", Math.toDegrees(L.elevation()), L.solarHours()));
        L = at(a, 0, subLon - 90, 0, t); check(Math.abs(Math.toDegrees(L.elevation())) < 0.01 && L.morning() && Math.abs(L.solarHours() - 6) < 0.01, String.format("90 deg west of the subsolar point: elevation %.3f, morning %b, %.2f h, timeOfDay %.3f", Math.toDegrees(L.elevation()), L.morning(), L.solarHours(), L.timeOfDay()));
        L = at(a, 0, subLon + 90, 0, t); check(Math.abs(Math.toDegrees(L.elevation())) < 0.01 && !L.morning() && Math.abs(L.solarHours() - 18) < 0.01, String.format("90 deg east: elevation %.3f, morning %b, %.2f h, timeOfDay %.3f", Math.toDegrees(L.elevation()), L.morning(), L.solarHours(), L.timeOfDay()));
        for (double lat : new double[]{45, 80, 89, -60}) {
            L = at(a, lat, subLon, 0, t);
            check(Math.abs(Math.toDegrees(L.elevation()) - (90 - Math.abs(lat))) < 0.05, String.format("latitude %.0f at local noon: elevation %.2f (expect %.0f), sun towards %s", lat, Math.toDegrees(L.elevation()), 90 - Math.abs(lat), L.sun()[1] > 0.9999 ? "zenith" : "the equator side"));
        }
        // sun follows the day: elevation at a fixed place over one solar day
        double maxE = -99, minE = 99;
        for (int i = 0; i < 1200; i++) { L = at(a, 30, 10, 0, i); maxE = Math.max(maxE, Math.toDegrees(L.elevation())); minE = Math.min(minE, Math.toDegrees(L.elevation())); }
        check(Math.abs(maxE - 60) < 0.3 && Math.abs(minE + 60) < 0.3, String.format("30N over one day: elevation from %.1f to %.1f (expect -60..60)", minE, maxE));
        L = at(a, 30, 10, 0, 0); SkyMath.Local L2 = at(a, 30, 10, 0, 1200);
        check(Math.abs(L.elevation() - L2.elevation()) < 1e-9, "same place, one solar day later: same sun");
        // horizon dip with height
        for (double h : new double[]{0, 100, 300, 1000}) {
            L = at(a, 0, subLon + 100, h, t);
            System.out.printf("     height %4.0f m: geometric elevation %.1f deg, horizon dip %.1f deg, apparent %.1f deg -> %s, timeOfDay %.3f%n", h, Math.toDegrees(L.elevation()), Math.toDegrees(L.dip()), Math.toDegrees(L.apparentElevation()), L.apparentElevation() > 0 ? "sunlit" : "in the planet's shadow", L.timeOfDay());
        }
        // globe vs sky: the ground is lit exactly where the sky says the sun is up (h = 0)
        java.util.Random r = new java.util.Random(4); int bad = 0; double worst = 0;
        for (int i = 0; i < 20000; i++) {
            double x = -2048 + 4096 * r.nextDouble(), z = -1536 + 3072 * r.nextDouble();
            if (a.sphere().faceAt(x, z) == null) continue;
            double tt = r.nextDouble() * 5000;
            Chart c = Chart.at(a, x, z);
            double cx = x + r.nextGaussian() * 60, cz = z + r.nextGaussian() * 60;
            c.update(cx, cz);
            GlobeFrame.Axes ax = GlobeFrame.at(c, a.sphere(), cx, cz);
            SkyMath.Local l = SkyMath.local(ax, 0, R, Celestial.sunBody(tt), Celestial.moonBody(tt));
            D3 s = Celestial.sunBody(tt);
            double globeLight = s.x() * ax.under().x() + s.y() * ax.under().y() + s.z() * ax.under().z();
            worst = Math.max(worst, Math.abs(globeLight - Math.sin(l.elevation())));
            V3 back = ax.toPlanet(l.sun()[0], l.sun()[1], l.sun()[2]);
            if (Math.abs(back.x() - s.x()) + Math.abs(back.y() - s.y()) + Math.abs(back.z() - s.z()) > 1e-9) bad++;
        }
        check(worst < 1e-12, String.format("globe lighting (sun . surface normal) = sine of the sky's sun elevation everywhere, incl. turned faces/corners: worst %.1e", worst));
        check(bad == 0, "sun direction in your sky maps back to the same sun direction on the planet (all charts)");
        // face boundary: the same place seen through two different charts gives the same elevation and true direction
        int edgeBad = 0;
        for (int i = 0; i < 2000; i++) {
            Face f = Face.values()[r.nextInt(6)];
            double x0 = a.x0(f), z0 = a.z0(f), S = a.size();
            double x = x0 + S * r.nextDouble(), z = z0 + 0.3; // just inside the north edge
            Chart c1 = Chart.at(a, a.toCanonicalX(x), z);
            double tt = r.nextDouble() * 5000;
            GlobeFrame.Axes A1 = GlobeFrame.at(c1, a.sphere(), a.toCanonicalX(x), z);
            // walk the chart across the edge and back to the same physical point via the neighbour
            Chart c2 = Chart.at(a, a.toCanonicalX(x), z - 0.6);
            GlobeFrame.Axes A2 = GlobeFrame.at(c2, a.sphere(), a.toCanonicalX(x), z - 0.6);
            SkyMath.Local l1 = SkyMath.local(A1, 0, R, Celestial.sunBody(tt), Celestial.moonBody(tt));
            SkyMath.Local l2 = SkyMath.local(A2, 0, R, Celestial.sunBody(tt), Celestial.moonBody(tt));
            if (Math.abs(l1.elevation() - l2.elevation()) > Math.toRadians(0.1)) edgeBad++;
        }
        check(edgeBad == 0, "across face edges (1.2 blocks apart, two charts): sun elevation continuous within 0.1 deg");
        // moon: its own orbit, phases cycle over 8 days
        StringBuilder ph = new StringBuilder();
        for (int d = 0; d < 9; d++) ph.append(Celestial.moonPhase(d * 1200.0)).append(' ');
        System.out.println("     moon phase at each noon for 9 days: " + ph);
        double defaultYear = Celestial.yearSeconds;
        check(defaultYear == 20 * 1200.0, "default year lasts 20 solar days");
        check(Math.abs(2 * Math.PI / Celestial.siderealRotationRate() - 1142.857) < 0.01,
                "default sidereal day lasts 1142.9 s");
        try {
            Celestial.yearSeconds = Double.POSITIVE_INFINITY;
            check(Celestial.siderealRotationRate() == 2 * Math.PI / 1200.0,
                    "without orbital motion the sidereal day equals the 1200 s solar day");
        } finally {
            Celestial.yearSeconds = defaultYear;
        }
        System.out.println(fails == 0 ? "all passed" : fails + " FAILED");
        if (fails > 0) System.exit(1);
    }
}
