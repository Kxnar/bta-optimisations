package dev.kxnar.bta.mesh;

/**
 * The box around the geometry of a section, in blocks from the corner of the section. Six signed bytes in one long, as
 * there are many of these to read in every frame.
 */
public final class MeshBounds {
    private MeshBounds() {}

    /** Not known, because something reaches far out of its section. */
    public static final long UNKNOWN = 0;

    private static final long KNOWN = Long.MIN_VALUE;
    /** Geometry further out than this gets no box. */
    private static final int FURTHEST = 100;

    public static long of(int lowX, int lowY, int lowZ, int highX, int highY, int highZ) {
        long bounds = KNOWN;
        int shift = 0;
        for (int side : new int[] {lowX, lowY, lowZ, highX, highY, highZ}) {
            if (side < -FURTHEST || side > FURTHEST) return UNKNOWN;
            bounds |= (side & 255L) << shift;
            shift += Byte.SIZE;
        }
        return bounds;
    }

    public static boolean areKnown(long bounds) {
        return bounds < 0;
    }

    public static int lowX(long bounds) {
        return (byte) bounds;
    }

    public static int lowY(long bounds) {
        return (byte) (bounds >> 8);
    }

    public static int lowZ(long bounds) {
        return (byte) (bounds >> 16);
    }

    public static int highX(long bounds) {
        return (byte) (bounds >> 24);
    }

    public static int highY(long bounds) {
        return (byte) (bounds >> 32);
    }

    public static int highZ(long bounds) {
        return (byte) (bounds >> 40);
    }

    /** Whether nothing lies outside of the section itself. */
    static boolean areWithinSection(long bounds) {
        return areKnown(bounds)
                && lowX(bounds) >= 0
                && lowY(bounds) >= 0
                && lowZ(bounds) >= 0
                && highX(bounds) <= 16
                && highY(bounds) <= 16
                && highZ(bounds) <= 16;
    }
}
