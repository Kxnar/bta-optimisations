package btaoptimisations.mesh;

/**
 * Finds out which faces of a section are connected by transparent blocks. If two are not, you cannot see through the
 * section from one to the other.
 *
 * <p>The result is a 6 x 6 table in one long. Bit {@code 6 * a + b} says that faces a and b are connected, with the faces
 * in the order -X +X -Y +Y -Z +Z.
 */
public final class SectionOpenings {
    private SectionOpenings() {}

    public static final long ALL = (1L << 6 * 6) - 1;

    private static final int WEST = 1, EAST = 2, DOWN = 4, UP = 8, NORTH = 16, SOUTH = 32;
    /** It takes at least this many solid blocks to separate two faces. */
    private static final int SMALLEST_WALL = 16 * 16;

    /**
     * A flood fill that handles 16 blocks at once: a row along X is an int with one bit per block, bit 0 at the west end.
     * Rows are numbered {@code y << 4 | z}, so the row above is 16 further and the row to the south is 1 further.
     */
    static final class Search {
        /** The transparent blocks of each row. {@link #run} uses them up. */
        final int[] clear = new int[256];

        /** Where to continue: {@code row << 16 | blocks}. */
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
                boolean isAtWestEnd = (blocks & 1) != 0, isAtEastEnd = (blocks & 1 << 15) != 0;
                if (isAtWestEnd) faces |= WEST;
                if (isAtEastEnd) faces |= EAST;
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

        /**
         * Spreads to both sides within the row until solid blocks stop it. {@code blocks << 1 | blocks >>> 1} are the
         * neighbours of all blocks at once.
         */
        private static int widen(int blocks, int clear) {
            int before;
            do {
                before = blocks;
                blocks |= (blocks << 1 | blocks >>> 1) & clear;
            } while (blocks != before);
            return blocks;
        }

        /** Every face in the set is connected to all of the set, so each of their rows in the table is the set itself. */
        private static long connectAll(int faces) {
            long result = 0;
            for (int face = 0; face < 6; face++) if ((faces >> face & 1) != 0) result |= (long) faces << 6 * face;
            return result;
        }
    }
}
