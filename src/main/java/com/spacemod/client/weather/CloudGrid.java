package com.spacemod.client.weather;

/** A corner is {apexX, apexZ, gapSignX, gapSignZ}, or null on a flat chart. */
final class CloudGrid {
    private CloudGrid() {}

    static double origin(double camera, int width, double[] gap, int axis) {
        double anchor = gap == null ? 0 : gap[axis];
        return anchor + Math.floor((camera - anchor) / width) * width;
    }

    // No cell crosses either axis through the apex. Only the missing quadrant is hidden.
    static boolean hidden(double[] gap, double x, double z) {
        return gap != null && (x - gap[0]) * gap[2] > 0 && (z - gap[1]) * gap[3] > 0;
    }

    static double[] farEdges(double camera, int width, int radius, double[] gap, int axis) {
        double start = origin(camera, width, gap, axis) - radius * width;
        double[] edges = new double[2 * radius + 1];
        for (int i = 0; i < edges.length; i++) {
            double edge = start + i * width;
            // Offset the far mesh to avoid depth fighting, but pin the apex and
            // keep equal radial subdivisions on the two edges the fan joins.
            edges[i] = edge + (gap == null ? 4 : 4 * Math.signum(edge - gap[axis]));
        }
        return edges;
    }
}
