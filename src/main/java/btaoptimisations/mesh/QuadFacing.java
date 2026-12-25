package btaoptimisations.mesh;

/**
 * Which way a quad points. Quads are only visible from the front, so a camera north of a section sees none of its quads
 * that point south. Meshes are sorted by this, and the runs that point away are not drawn.
 */
public final class QuadFacing {
    private QuadFacing() {}

    /** BTA's numbers for the sides: -X +X -Y +Y -Z +Z. */
    private static final int WEST = 0, EAST = 1, DOWN = 2, UP = 3, NORTH = 4, SOUTH = 5;
    /** Not parallel to a side of a block. */
    public static final int OTHER = 6;

    public static final int COUNT = 7;

    /**
     * The order of the runs in a mesh. From above the ground you usually see the tops and two sides that meet. Those are
     * neighbours here, so one draw covers them.
     */
    public static final int[] ORDER = {OTHER, UP, WEST, NORTH, EAST, SOUTH, DOWN};
    /** The reverse of {@link #ORDER}. */
    static final int[] RANK = new int[COUNT];

    static {
        for (int place = 0; place < COUNT; place++) RANK[ORDER[place]] = place;
    }

    public static final int ALL = (1 << COUNT) - 1;

    /**
     * Which facings the camera may see: bit i stands for {@code ORDER[i]}. The result is {@link #ALL} only if the camera
     * is inside the bounds or right next to them.
     *
     * <p>This avoids {@code if}, because the processor cannot predict the answers and each wrong guess costs about 15
     * cycles. {@code a < b} becomes the sign bit of {@code a - b}, which is then shifted to its place.
     *
     * @param x,y,z the camera, in blocks from the corner of the section
     */
    public static int visible(float x, float y, float z, long bounds) {
        int other = 1;
        // The extra block is a margin for rounding.
        return other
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
            // It is drawn as the triangles 0 1 2 and 0 2 3. Both have to point the same way.
            float first = crossProduct(corners, axis, 1, 2), second = crossProduct(corners, axis, 2, 3);
            if (first > 0 && second >= 0 || first >= 0 && second > 0) return axis * 2 + 1;
            if (first < 0 && second <= 0 || first <= 0 && second < 0) return axis * 2;
            return OTHER;
        }
        return OTHER;
    }

    /** One axis of the cross product of two edges: positive if the triangle 0, second, third points along the axis. */
    private static float crossProduct(float[] corners, int axis, int second, int third) {
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        float secondU = corners[second * 3 + u] - corners[u], secondV = corners[second * 3 + v] - corners[v];
        float thirdU = corners[third * 3 + u] - corners[u], thirdV = corners[third * 3 + v] - corners[v];
        return secondU * thirdV - secondV * thirdU;
    }
}
