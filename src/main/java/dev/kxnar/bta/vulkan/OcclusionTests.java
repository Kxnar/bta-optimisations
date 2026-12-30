package dev.kxnar.bta.vulkan;

import dev.kxnar.bta.mesh.MeshBounds;
import java.nio.IntBuffer;
import java.util.Arrays;

/**
 * Boxes around sections, for the GPU to compare with what has been drawn so far. Where a pixel of a box shows, the
 * shader has the draws that belong to it take place. It also leaves an answer for the CPU, which reads it once the frame is
 * done. See occlusion_test.vert and occlusion_test.frag.
 */
final class OcclusionTests {
    /** Each has 12 vertices, and the numbers of those have to fit into the 16 bits of an index. */
    static final int MAX_BOXES = 5461;
    /** Nobody can see more than three sides of a box. */
    static final int INDICES_PER_BOX = 3 * DrawCalls.VERTICES_PER_FACE;
    /** Ints per box. See {@link #add} for what they are. The shader has the same number. */
    static final int WORDS = 6;
    /** Ints before the boxes, with one bit for each box that has a visible pixel. The shader has the same number. */
    static final int ANSWER_WORDS = (MAX_BOXES + 31) / 32;

    /**
     * Added to a number of draws that are in their list already, but without instances. A visible box gives them one. All
     * others are copied to {@link TerrainCommands#shownStart}. The shader has the same number.
     */
    static final int TURN_ON = 1 << 31;

    final int[] boxes = new int[MAX_BOXES * WORDS];
    int count;

    /** What the answers are about: meshes, see {@link TerrainPlanner}, and next to each the number of its box. */
    private int[] meshes = new int[4096], boxOfMesh = new int[4096];

    private int meshCount;
    private final int[] answerBits = new int[ANSWER_WORDS];

    private double eyeX, eyeY, eyeZ;
    private int originX, originY, originZ;

    void clear() {
        count = 0;
        meshCount = 0;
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
        return count == MAX_BOXES;
    }

    /** The next box to be added also tells whether this mesh is visible. */
    void askAbout(int mesh) {
        if (meshCount == meshes.length) {
            int next = meshCount * 2;
            meshes = Arrays.copyOf(meshes, next);
            boxOfMesh = Arrays.copyOf(boxOfMesh, next);
        }
        meshes[meshCount] = mesh;
        boxOfMesh[meshCount] = count;
        meshCount++;
    }

    /**
     * @param firstDraw in the list of all draws of {@link TerrainCommands}
     * @param draws how many of them belong to this box. Can be 0, if only the answer matters. See {@link #TURN_ON}.
     */
    void add(int lowX, int lowY, int lowZ, int highX, int highY, int highZ, int firstDraw, int draws) {
        int box = count++ * WORDS;
        boxes[box] = Float.floatToRawIntBits(lowX - originX);
        boxes[box + 1] = Float.floatToRawIntBits(lowY - originY);
        boxes[box + 2] = Float.floatToRawIntBits(lowZ - originZ);
        // Bits 0-7, 8-15 and 16-23 are the size in blocks along x, y and z. MeshBounds stay within 100 blocks of the
        // corner of a section, so even two neighbours together are no longer than 216, which fits into a byte.
        // Bits 24-25, 26-27 and 28-29 are which side faces the eye along x, y and z, as facingSide returns it.
        int size = highX - lowX | highY - lowY << 8 | highZ - lowZ << 16;
        int sides =
                facingSide(eyeX, lowX, highX) | facingSide(eyeY, lowY, highY) << 2 | facingSide(eyeZ, lowZ, highZ) << 4;
        boxes[box + 3] = size | sides << 24;
        boxes[box + 4] = firstDraw * DrawList.WORDS;
        boxes[box + 5] = draws;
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
    private static int facingSide(double eye, int low, int high) {
        return eye < low ? 1 : eye > high ? 2 : 0;
    }

    /**
     * Reads what the GPU has found out.
     * @param from in ints
     * @param wasSeen bitset by mesh. Changes for those that were tested.
     */
    void readAnswers(IntBuffer buffer, int from, long[] wasSeen) {
        // One copy, as each read of this memory can take as long as hundreds of other instructions.
        int words = (count + 31) >>> 5;
        buffer.get(from, answerBits, 0, words);
        int[] bits = answerBits, meshList = meshes, boxList = boxOfMesh;
        for (int i = 0; i < meshCount; i++) {
            int box = boxList[i];
            int mesh = meshList[i];
            int word = mesh >>> 6;
            long mask = 1L << mesh;
            if ((bits[box >>> 5] & (1 << box)) != 0) wasSeen[word] |= mask;
            else wasSeen[word] &= ~mask;
        }
    }
}
