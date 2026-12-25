package btaoptimisations.mesh;

import java.util.Arrays;
import org.joml.Matrix4f;

/**
 * What part of the renderer's grid is in the picture. The usual way is to test each section against the six planes around
 * the picture (frustum culling). A vertical line crosses each plane only once, so it is faster to find the lowest and the
 * highest visible layer of each column.
 *
 * <p>Layers are 16 blocks high. Layer 0 is the open space below the world, layer 1 the lowest section, and the last one
 * the open space above the world.
 */
final class FrustumColumns {
    private static final int PLANES = 6;
    /** In layers, for rounding. */
    private static final float TOLERANCE = 0.001f;
    /** A plane is upright if the height matters less than this compared with the other directions. */
    private static final float UPRIGHT = 1e-4f;

    private final int sizeX, sizeZ, layers;
    /** The first and last layer in the picture, by z and then x. */
    private final float[] lowest, highest;

    /**
     * Four numbers a, b, c, d per plane. A point relative to the camera is on the inner side if
     * {@code a * x + b * y + c * z + d >= 0}.
     */
    private final float[] planes = new float[PLANES * 4];
    /** For the current plane: a * x at the lowest corner of each column. */
    private final float[] distancesAlongX;

    private double cameraX, cameraY, cameraZ;

    FrustumColumns(int sizeX, int sizeZ, int layers) {
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
        this.layers = layers;
        lowest = new float[sizeX * sizeZ];
        highest = new float[sizeX * sizeZ];
        distancesAlongX = new float[sizeX];
    }

    /**
     * @param clip from positions relative to x y z to the picture
     * @param firstX,firstZ the lowest column of the grid
     */
    void update(Matrix4f clip, double x, double y, double z, int firstX, int firstZ) {
        cameraX = x;
        cameraY = y;
        cameraZ = z;
        findPlanes(clip);
        Arrays.fill(lowest, 0);
        Arrays.fill(highest, layers - 1);
        for (int plane = 0; plane < PLANES; plane++) if (!isUpright(plane)) limitHeights(plane, firstX, firstZ);
        // The open space goes on forever, so its layers are visible even if the picture is far above or below them.
        for (int column = 0; column < lowest.length; column++) {
            lowest[column] = Math.min(lowest[column], layers - 1);
            highest[column] = Math.max(highest[column], 0);
        }
        for (int plane = 0; plane < PLANES; plane++) if (isUpright(plane)) removeColumns(plane, firstX, firstZ);
    }

    /**
     * Left, right, bottom, top, near and far. Each is the last row of the matrix plus or minus one of the others, a trick
     * known as the <a href="https://www.gamedevs.org/uploads/fast-extraction-viewing-frustum-planes-from-world-view-projection-matrix.pdf">
     * Gribb-Hartmann method</a>.
     */
    private void findPlanes(Matrix4f m) {
        for (int plane = 0; plane < PLANES; plane++) {
            float sign = plane % 2 == 0 ? 1 : -1;
            int row = plane / 2, at = plane * 4;
            planes[at] = m.m03() + sign * (row == 0 ? m.m00() : row == 1 ? m.m01() : m.m02());
            planes[at + 1] = m.m13() + sign * (row == 0 ? m.m10() : row == 1 ? m.m11() : m.m12());
            planes[at + 2] = m.m23() + sign * (row == 0 ? m.m20() : row == 1 ? m.m21() : m.m22());
            planes[at + 3] = m.m33() + sign * (row == 0 ? m.m30() : row == 1 ? m.m31() : m.m32());
        }
    }

    private boolean isUpright(int plane) {
        float a = planes[plane * 4], b = planes[plane * 4 + 1], c = planes[plane * 4 + 2];
        return Math.abs(b) <= UPRIGHT * (Math.abs(a) + Math.abs(c));
    }

    /** Solves the plane's equation for the height at which each column passes through it. */
    private void limitHeights(int plane, int firstX, int firstZ) {
        float b = planes[plane * 4 + 1], c = planes[plane * 4 + 2];
        float scale = -1 / (16 * b);
        float cameraLayer = (float) (cameraY / 16 + 1);
        float reach = prepare(plane, firstX);
        for (int z = 0; z < sizeZ; z++) {
            float alongZ = c * (float) ((firstZ + z) * 16 - cameraZ) + reach;
            int row = z * sizeX;
            // Two loops without conditions inside, which the compiler can turn into vector code.
            if (b > 0) {
                for (int x = 0; x < sizeX; x++) {
                    float height = (distancesAlongX[x] + alongZ) * scale + cameraLayer - TOLERANCE;
                    lowest[row + x] = Math.max(lowest[row + x], height);
                }
            } else {
                for (int x = 0; x < sizeX; x++) {
                    float height = (distancesAlongX[x] + alongZ) * scale + cameraLayer + TOLERANCE;
                    highest[row + x] = Math.min(highest[row + x], height);
                }
            }
        }
    }

    /** Leaves out the columns that are completely behind an upright plane. */
    private void removeColumns(int plane, int firstX, int firstZ) {
        float b = planes[plane * 4 + 1], c = planes[plane * 4 + 2];
        float reach = prepare(plane, firstX) + Math.abs(b) * (float) (Math.abs(cameraY) + 16 * layers);
        for (int z = 0; z < sizeZ; z++) {
            float alongZ = c * (float) ((firstZ + z) * 16 - cameraZ) + reach;
            for (int x = 0; x < sizeX; x++) if (distancesAlongX[x] + alongZ < 0) highest[z * sizeX + x] = -1;
        }
    }

    /**
     * Fills in {@link #distancesAlongX}.
     *
     * @return what to add to the value at the lowest corner of a section to get that of its innermost corner
     */
    private float prepare(int plane, int firstX) {
        float a = planes[plane * 4], b = planes[plane * 4 + 1], c = planes[plane * 4 + 2], d = planes[plane * 4 + 3];
        for (int x = 0; x < sizeX; x++) distancesAlongX[x] = a * (float) ((firstX + x) * 16 - cameraX);
        float tolerance = 0.05f * (Math.abs(a) + Math.abs(b) + Math.abs(c));
        return 16 * (Math.max(a, 0) + Math.max(b, 0) + Math.max(c, 0)) + tolerance + d;
    }

    /** One bit per layer of a column that is in the picture, bit 0 for layer 0. */
    int layersInside(int column) {
        float low = lowest[column];
        int from = (int) low, to = (int) highest[column];
        if (from < low) from++;
        // Layers 0 to "to", without those below "from". For 2 to 4: 0011111 & ...1111100 = 0011100.
        return (1 << to + 1) - 1 & -1 << from;
    }

    /** Whether some part of a box may be in the picture. */
    boolean touches(double x0, double y0, double z0, double x1, double y1, double z1) {
        for (int at = 0; at < planes.length; at += 4) {
            float a = planes[at], b = planes[at + 1], c = planes[at + 2];
            // If the innermost corner of the box is outside, so is the rest.
            float x = (float) ((a > 0 ? x1 : x0) - cameraX);
            float y = (float) ((b > 0 ? y1 : y0) - cameraY);
            float z = (float) ((c > 0 ? z1 : z0) - cameraZ);
            if (a * x + b * y + c * z + planes[at + 3] < 0) return false;
        }
        return true;
    }
}
