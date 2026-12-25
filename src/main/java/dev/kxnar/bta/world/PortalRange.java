package dev.kxnar.bta.world;

/** Minimum horizontal distance to a column centre in a complete candidate chunk. */
public final class PortalRange {
    private PortalRange() {}

    private static double separation(int chunk, double point) {
        double min = (double) chunk * 16.0 + 0.5;
        // The continuous interval also contains the interior half-integer centres.
        if (point < min) return min - point;
        if (point > min + 15) return min + 15 - point;
        return 0;
    }

    public static boolean outside(int cx, int cz, double x, double z, double best) {
        if (!(best >= 0) || !Double.isFinite(x) || !Double.isFinite(z)) return false;
        double dx = separation(cx, x), dz = separation(cz, z);
        return dx * dx + dz * dz >= best;
    }
}
