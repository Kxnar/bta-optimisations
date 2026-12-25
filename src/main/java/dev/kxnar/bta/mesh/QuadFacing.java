package dev.kxnar.bta.mesh;

/**
 * Which way a quad points. Front faces of a section can only be seen from one
 * side, so quads are stored in runs of equal facing and whole runs are skipped.
 */
public final class QuadFacing {
    private QuadFacing() {}
    /** -X +X -Y +Y -Z +Z, then everything that is not parallel to an axis. */
    public static final int OTHER = 6, COUNT = 7;
    /**
     * Storage order. Neighbouring runs are usually visible together, because a
     * camera above the ground sees tops and two adjacent sides of most sections.
     */
    public static final int[] ORDER = {OTHER, 3, 0, 4, 1, 5, 2};

    static final int[] RANK = new int[COUNT];

    static {
        for (int i = 0; i < COUNT; i++) RANK[ORDER[i]] = i;
    }

    /** Runs that a camera at this offset from the section's corner may see. Bits follow {@link #ORDER}. */
    public static int visible(float x, float y, float z, int x0, int y0, int z0, int x1, int y1, int z1) {
        // A block of slack is far more than any rounding and costs almost nothing.
        int mask = 1;
        if (y > y0 - 1) mask |= 1 << 1;
        if (x < x1 + 1) mask |= 1 << 2;
        if (z < z1 + 1) mask |= 1 << 3;
        if (x > x0 - 1) mask |= 1 << 4;
        if (z > z0 - 1) mask |= 1 << 5;
        if (y < y1 + 1) mask |= 1 << 6;
        return mask;
    }

    /**
     * The same without branches, for a section in {@link VisibleSections#rows}. The order in which sections
     * come does not tell what they show, so the processor would guess wrong all the time.
     */
    public static int visible(float x, float y, float z, int low, int high) {
        return 1
                | less((byte) (low >> 8) - 1 - y) << 1
                | less(x - ((byte) (low >> 24) + 1)) << 2
                | less(z - ((byte) (high >> 8) + 1)) << 3
                | less((byte) low - 1 - x) << 4
                | less((byte) (low >> 16) - 1 - z) << 5
                | less(y - ((byte) high + 1)) << 6;
    }
    /** All of them, which is only possible from inside of the box, or right next to it. */
    public static final int ALL = (1 << COUNT) - 1;

    private static int less(float difference) {
        return Float.floatToRawIntBits(difference) >>> 31;
    }

    /** Facing of a triangulated quad from its first three corners and the last. */
    static int of(float[] c) {
        for (int axis = 0; axis < 3; axis++) {
            float at = c[axis];
            if (c[3 + axis] != at || c[6 + axis] != at || c[9 + axis] != at) continue;
            int u = (axis + 1) % 3, v = (axis + 2) % 3;
            float a = (c[3 + u] - c[u]) * (c[6 + v] - c[v]) - (c[3 + v] - c[v]) * (c[6 + u] - c[u]);
            float b = (c[6 + u] - c[u]) * (c[9 + v] - c[v]) - (c[6 + v] - c[v]) * (c[9 + u] - c[u]);
            if (a > 0 && b >= 0 || a >= 0 && b > 0) return axis * 2 + 1;
            if (a < 0 && b <= 0 || a <= 0 && b < 0) return axis * 2;
            return OTHER;
        }
        return OTHER;
    }
}
