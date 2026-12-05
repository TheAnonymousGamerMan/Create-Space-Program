import com.spacemod.orbit.*;
/** Checks the 3D map's spin matrix (JOML rotateY(-a) == D3.turnY(a)) and its planet-occlusion ray test. */
public class MapMathTest {
    static D3 rotY(D3 v, double t) { return new D3(v.x() * Math.cos(t) + v.z() * Math.sin(t), v.y(), -v.x() * Math.sin(t) + v.z() * Math.cos(t)); } // JOML rotateY
    static boolean hidden(D3 eye, D3 p) { D3 d = p.sub(eye); double l = d.length(); d = d.scale(1 / l);
        double b = eye.dot(d), c = eye.dot(eye) - 1, disc = b * b - c; if (disc < 0) return false; double t0 = -b - Math.sqrt(disc); return t0 > 1e-6 && t0 < l - 1e-3; }
    public static void main(String[] a) {
        int fails = 0;
        D3 v = new D3(0.3, 0.5, -0.8); double ang = 1.234;
        boolean ok = rotY(v, -ang).sub(v.turnY(ang)).length() < 1e-12; System.out.println((ok ? "ok   " : "FAIL ") + "globe spin: rotateY(-angle) matches turnY(angle)"); if (!ok) fails++;
        D3 eye = new D3(0, 0, 5);
        Object[][] cases = {{new D3(0, 0, 1.2), false, "point on the near side"}, {new D3(0, 0, -1.2), true, "point behind the planet"},
                {new D3(1.5, 0, -1.2), false, "point beside the planet, past it"}, {new D3(0, 0, 1.0), false, "surface point facing the camera"},
                {new D3(0, 0, -1.0), true, "surface point on the far side"}};
        for (Object[] c : cases) { boolean h = hidden(eye, (D3) c[0]); ok = h == (Boolean) c[1]; System.out.println((ok ? "ok   " : "FAIL ") + c[2] + (h ? " hidden" : " visible")); if (!ok) fails++; }
        System.out.println(fails == 0 ? "all passed" : fails + " FAILED");
    }
}
