package dev.kxnar.bta.mesh;

/**
 * Which way a quad points. Only its front can be seen, so a camera to the north of a section sees none of its quads
 * that point south. The quads of a section are sorted by this, and runs that cannot be seen are not drawn.
 */
public final class QuadFacing {
    private QuadFacing() {}

    /** The sides have the numbers of BTA's: -X +X -Y +Y -Z +Z. */
    private static final int WEST = 0, EAST = 1, DOWN = 2, UP = 3, NORTH = 4, SOUTH = 5;
    /** Not parallel to a side of a block. */
    public static final int OTHER = 6;

    public static final int COUNT = 7;

    /**
     * The order in which a mesh has them. From above the ground one usually sees the tops and two sides that meet, so
     * those are next to each other and need only one draw.
     */
    public static final int[] ORDER = {OTHER, UP, WEST, NORTH, EAST, SOUTH, DOWN};
    /** The place of each one in {@link #ORDER}. */
    static final int[] RANK = new int[COUNT];

    static {
        for (int place = 0; place < COUNT; place++) RANK[ORDER[place]] = place;
    }

    /** One bit for each of them. */
    public static final int ALL = (1 << COUNT) - 1;

    /**
     * Which ones may be seen, as bits in the order of {@link #ORDER}. They are all visible from inside of the bounds and
     * right next to them, and never otherwise.
     *
     * <p>Sections come in no particular order, so the processor could not guess the outcome of comparisons. This takes
     * the sign of differences instead.
     *
     * @param x,y,z the camera, in blocks from the corner of the section
     */
    public static int visible(float x, float y, float z, long bounds) {
        // One block of tolerance is far more than any rounding, and costs almost nothing.
        return 1
                | isNegative(MeshBounds.lowY(bounds) - 1 - y) << 1
                | isNegative(x - (MeshBounds.highX(bounds) + 1)) << 2
                | isNegative(z - (MeshBounds.highZ(bounds) + 1)) << 3
                | isNegative(MeshBounds.lowX(bounds) - 1 - x) << 4
                | isNegative(MeshBounds.lowZ(bounds) - 1 - z) << 5
                | isNegative(y - (MeshBounds.highY(bounds) + 1)) << 6;
    }

    private static int isNegative(float number) {
        return Float.floatToRawIntBits(number) >>> 31;
    }

    /** @param corners x, y and z of the corners in turn */
    static int of(float[] corners) {
        for (int axis = 0; axis < 3; axis++) {
            float height = corners[axis];
            if (corners[3 + axis] != height || corners[6 + axis] != height || corners[9 + axis] != height) continue;
            // The quad is drawn as the triangles 0 1 2 and 0 2 3. Both have to point the same way.
            float first = turn(corners, axis, 1, 2), second = turn(corners, axis, 2, 3);
            if (first > 0 && second >= 0 || first >= 0 && second > 0) return axis * 2 + 1;
            if (first < 0 && second <= 0 || first <= 0 && second < 0) return axis * 2;
            return OTHER;
        }
        return OTHER;
    }

    /** The cross product of the ways from corner 0 to two others: positive if the triangle points along the axis. */
    private static float turn(float[] corners, int axis, int second, int third) {
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        float secondU = corners[second * 3 + u] - corners[u], secondV = corners[second * 3 + v] - corners[v];
        float thirdU = corners[third * 3 + u] - corners[u], thirdV = corners[third * 3 + v] - corners[v];
        return secondU * thirdV - secondV * thirdU;
    }
}
