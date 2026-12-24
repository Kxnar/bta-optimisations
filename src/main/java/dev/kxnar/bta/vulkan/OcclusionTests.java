package dev.kxnar.bta.vulkan;

import dev.kxnar.bta.mesh.MeshBounds;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.IntBuffer;

/**
 * Boxes around sections, for the GPU to compare with what has been drawn so far. Where a pixel of a box shows, the
 * shader turns on the draws that belong to it. It also leaves an answer for the CPU, which reads it once the frame is
 * done. See occlusion_test.vert and occlusion_test.frag.
 */
final class OcclusionTests {
    /** With 12 vertices each, the numbers of all vertices fit into 16 bits. */
    static final int MOST = 5461;
    /** From three sides, as nobody can see more of a box. */
    static final int INDICES = 3 * DrawCalls.VERTICES_PER_FACE;
    /** Ints per box: three floats with its lowest corner, size and sides, and its draws. The shader has the same. */
    static final int WORDS = 6;
    /** Ints before the boxes, with one bit for each box that has a visible pixel. The shader has the same. */
    static final int ANSWER_WORDS = (MOST + 31) / 32;

    final int[] boxes = new int[MOST * WORDS];
    int count;

    /** What the answers are about: meshes, see {@link TerrainPlanner}, and next to each the number of its box. */
    private final IntArrayList meshes = new IntArrayList(), boxOfMesh = new IntArrayList();

    private double eyeX, eyeY, eyeZ;
    private int originX, originY, originZ;

    void clear() {
        count = 0;
        meshes.clear();
        boxOfMesh.clear();
    }

    /**
     * Has to come before any box.
     * @param camera the GPU gets positions relative to the block it is in
     * @param eyeX,eyeY,eyeZ where all lines of sight meet
     */
    void setEye(TerrainCamera camera, double eyeX, double eyeY, double eyeZ) {
        this.eyeX = eyeX;
        this.eyeY = eyeY;
        this.eyeZ = eyeZ;
        originX = camera.blockX();
        originY = camera.blockY();
        originZ = camera.blockZ();
    }

    boolean isFull() {
        return count == MOST;
    }

    /** The next box to be added also tells whether this mesh is visible. */
    void askAbout(int mesh) {
        meshes.add(mesh);
        boxOfMesh.add(count);
    }

    /**
     * @param firstDraw in the list of all draws of {@link TerrainCommands}
     * @param draws how many to turn on. Can be 0, if only the answer matters.
     */
    void add(int lowX, int lowY, int lowZ, int highX, int highY, int highZ, int firstDraw, int draws) {
        int at = count++ * WORDS;
        boxes[at] = Float.floatToRawIntBits(lowX - originX);
        boxes[at + 1] = Float.floatToRawIntBits(lowY - originY);
        boxes[at + 2] = Float.floatToRawIntBits(lowZ - originZ);
        int size = highX - lowX | highY - lowY << 8 | highZ - lowZ << 16;
        int sides = side(eyeX, lowX, highX) | side(eyeY, lowY, highY) << 2 | side(eyeZ, lowZ, highZ) << 4;
        boxes[at + 3] = size | sides << 24;
        boxes[at + 4] = DrawList.visibilityOf(firstDraw);
        boxes[at + 5] = draws;
    }

    /** @param x,y,z the corner of the section that the bounds belong to */
    void add(int x, int y, int z, long bounds, int firstDraw, int draws) {
        add(
                x + MeshBounds.lowX(bounds),
                y + MeshBounds.lowY(bounds),
                z + MeshBounds.lowZ(bounds),
                x + MeshBounds.highX(bounds),
                y + MeshBounds.highY(bounds),
                z + MeshBounds.highZ(bounds),
                firstDraw,
                draws);
    }

    /** Which of two opposite sides faces the eye: 1 for the lower one, 2 for the higher one, 0 if it is between them. */
    private static int side(double eye, int low, int high) {
        return eye < low ? 1 : eye > high ? 2 : 0;
    }

    /**
     * Reads what the GPU has found out.
     * @param from in ints
     * @param wasSeen by mesh. Changes for those that were tested.
     */
    void readAnswers(IntBuffer buffer, int from, boolean[] wasSeen) {
        // One copy, as each read of this memory can take as long as hundreds of other instructions.
        var bits = new int[(count + 31) / 32];
        buffer.get(from, bits);
        for (int i = 0; i < meshes.size(); i++) {
            int box = boxOfMesh.getInt(i);
            wasSeen[meshes.getInt(i)] = (bits[box / 32] >>> box % 32 & 1) != 0;
        }
    }
}
