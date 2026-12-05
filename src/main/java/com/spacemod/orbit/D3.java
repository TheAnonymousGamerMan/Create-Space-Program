package com.spacemod.orbit;

/** An immutable double-precision 3D vector (orbital maths; no Minecraft types). */
public record D3(double x, double y, double z) {
    public static final D3 ZERO = new D3(0, 0, 0);

    public D3 add(D3 o) { return new D3(x + o.x, y + o.y, z + o.z); }
    public D3 sub(D3 o) { return new D3(x - o.x, y - o.y, z - o.z); }
    public D3 scale(double s) { return new D3(x * s, y * s, z * s); }
    public D3 fma(double s, D3 o) { return new D3(x + s * o.x, y + s * o.y, z + s * o.z); }
    public double dot(D3 o) { return x * o.x + y * o.y + z * o.z; }
    public D3 cross(D3 o) { return new D3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x); }
    public double length() { return Math.sqrt(dot(this)); }
    public double lengthSq() { return dot(this); }
    public D3 normalize() { double l = length(); return l < 1e-300 ? this : scale(1.0 / l); }
    public D3 negate() { return new D3(-x, -y, -z); }

    /**
     * Turn about the planet's axis (+Y) by angle a, carrying +X towards +Z (the direction in which
     * longitude grows, see {@code CubeSphere.fromLatLon}).
     */
    public D3 turnY(double a) {
        double c = Math.cos(a), s = Math.sin(a);
        return new D3(x * c - z * s, y, x * s + z * c);
    }

    @Override
    public String toString() {
        return String.format("(%.3f, %.3f, %.3f)", x, y, z);
    }
}
