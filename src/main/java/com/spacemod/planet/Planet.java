package com.spacemod.planet;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * A celestial body that lives in one dimension.
 *
 * Round planets are cube spheres (see {@link CubeSphere}): an east-west band of four faces that
 * wraps every {@code circumference} blocks, plus two square polar caps.
 *
 * @param circumference equator length in blocks (4 cube faces); 0 = flat, infinite dimension.
 *                      MUST match the "circumference" values in the dimension's noise_settings JSON.
 */
public record Planet(String name, ResourceKey<Level> dimension, double gravity, int circumference) {

    public boolean isRound() {
        return circumference > 0;
    }

    public CubeSphere sphere() {
        return CubeSphere.of(circumference);
    }

    public double halfCircumference() {
        return circumference / 2.0;
    }

    public double radius() {
        return circumference / (2.0 * Math.PI);
    }

    /** Puts any X back into the canonical range [-C/2, C/2). */
    public double wrapX(double x) {
        double h = halfCircumference();
        return x - circumference * Math.floor((x + h) / circumference);
    }

    public double latitude(double x, double z) {
        return sphere().latitude(x, z);
    }

    public double longitude(double x, double z) {
        return sphere().longitude(x, z);
    }

    /** Canonical {x, z} of a latitude/longitude. */
    public double[] position(double lat, double lon) {
        CubeSphere s = sphere();
        CubeSphere.V3 p = CubeSphere.fromLatLon(lat, lon);
        CubeSphere.Face f = s.faceOf(p);
        return new double[]{s.x(f, p), s.z(f, p)};
    }

    /** e.g. "12.345°N 67.890°W" */
    public String formatLatLon(double x, double z) {
        return formatLatLonDegrees(latitude(x, z), longitude(x, z));
    }

    public static String formatLatLonDegrees(double lat, double lon) {
        return String.format("%.3f°%s %.3f°%s",
                Math.abs(lat), lat >= 0 ? "N" : "S",
                Math.abs(lon), lon >= 0 ? "E" : "W");
    }
}
