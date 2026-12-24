package dev.kxnar.bta.mesh;

/**
 * Which faces of a section one can see each other through. A line of sight that enters through one face can only leave
 * through another if a way of transparent blocks connects the two, however winding.
 *
 * <p>The result has six bits for each of the six faces, in the order -X +X -Y +Y -Z +Z: bit {@code 6 * a + b} says that
 * face a is connected to face b.
 */
public final class SectionOpenings {
    private SectionOpenings() {}

    /** Every face is connected to every other. */
    public static final long ALL = (1L << 36) - 1;

    private static final int WEST = 1, EAST = 2, DOWN = 4, UP = 8, NORTH = 16, SOUTH = 32;
    /** With fewer solid blocks than this, no wall can separate two faces. */
    private static final int SMALLEST_WALL = 16 * 16;

    /**
     * Finds connected openings by filling them, a row of 16 blocks at a time. A row along X is an int with a bit for
     * each block, and its index is y << 4 | z. Each thread has its own.
     */
    static final class Search {
        /** The transparent blocks. {@link #run} removes them. */
        final int[] clear = new int[256];

        /** Blocks still to be filled from: the index of the row in the upper half, and their bits in the lower. */
        private final int[] waiting = new int[4096];

        private int waitingCount;

        long run(int solidBlocks) {
            if (solidBlocks < SMALLEST_WALL) return ALL;
            long result = 0;
            for (int row = 0; row < clear.length; row++)
                while (clear[row] != 0) {
                    result |= connectAll(fill(row, Integer.lowestOneBit(clear[row])));
                    if (result == ALL) return result;
                }
            return result;
        }

        /** Removes the opening that this block belongs to, and returns the faces it reaches. */
        private int fill(int firstRow, int firstBlock) {
            int faces = 0;
            waitingCount = 0;
            wait(firstRow, firstBlock);
            while (waitingCount > 0) {
                int next = waiting[--waitingCount], row = next >>> 16;
                int blocks = widen(next & clear[row], clear[row]);
                if (blocks == 0) continue;
                clear[row] &= ~blocks;

                int y = row >> 4, z = row & 15;
                if ((blocks & 1) != 0) faces |= WEST;
                if ((blocks & 1 << 15) != 0) faces |= EAST;
                if (y == 0) faces |= DOWN;
                else wait(row - 16, blocks);
                if (y == 15) faces |= UP;
                else wait(row + 16, blocks);
                if (z == 0) faces |= NORTH;
                else wait(row - 1, blocks);
                if (z == 15) faces |= SOUTH;
                else wait(row + 1, blocks);
            }
            return faces;
        }

        private void wait(int row, int blocks) {
            if ((clear[row] & blocks) != 0) waiting[waitingCount++] = row << 16 | blocks;
        }

        /** Adds everything in the row that can be reached from these blocks without leaving it. */
        private static int widen(int blocks, int clear) {
            int before;
            do {
                before = blocks;
                blocks |= (blocks << 1 | blocks >>> 1) & clear;
            } while (blocks != before);
            return blocks;
        }

        private static long connectAll(int faces) {
            long result = 0;
            for (int face = 0; face < 6; face++) if ((faces >> face & 1) != 0) result |= (long) faces << 6 * face;
            return result;
        }
    }
}
