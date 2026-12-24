package dev.kxnar.bta.mesh;

/**
 * Which faces of a section are joined by cells one can see through. Six bits per
 * face, in the order -X +X -Y +Y -Z +Z. A line of sight that enters through one
 * face and leaves through another has to follow such a connection.
 */
public final class SectionOpenings {
    private SectionOpenings() {}

    public static final long ALL = (1L << 36) - 1;
    /** Fewer solid cells than this cannot seal a face off from the one opposite. */
    private static final int WALL = 256;

    /** One per thread. */
    static final class Search {
        /** See-through cells, one bit per X, index y&lt;&lt;4|z. */
        final int[] clear = new int[256];

        private final int[] stack = new int[4096];

        /** Consumes {@link #clear}. */
        long run(int solid) {
            if (solid < WALL) return ALL;
            if (solid == 4096) return 0;
            long result = 0;
            for (int row = 0; row < 256; row++)
                while (clear[row] != 0) {
                    result |= spread(row, Integer.lowestOneBit(clear[row]));
                    if (result == ALL) return result;
                }
            return result;
        }

        private long spread(int row, int seed) {
            int n = 0, faces = 0;
            stack[n++] = row << 16 | seed;
            while (n != 0) {
                int top = stack[--n], at = top >>> 16, open = clear[at], bits = top & open;
                if (bits == 0) continue;
                // Widen along X until nothing changes.
                for (int before = 0; before != bits; ) {
                    before = bits;
                    bits |= (bits << 1 | bits >>> 1) & open;
                }
                clear[at] = open & ~bits;
                int y = at >> 4, z = at & 15;
                faces |= (bits & 1) | (bits >>> 14 & 2);
                if (y == 0) faces |= 4;
                else if ((clear[at - 16] & bits) != 0) stack[n++] = at - 16 << 16 | bits;
                if (y == 15) faces |= 8;
                else if ((clear[at + 16] & bits) != 0) stack[n++] = at + 16 << 16 | bits;
                if (z == 0) faces |= 16;
                else if ((clear[at - 1] & bits) != 0) stack[n++] = at - 1 << 16 | bits;
                if (z == 15) faces |= 32;
                else if ((clear[at + 1] & bits) != 0) stack[n++] = at + 1 << 16 | bits;
            }
            long links = 0;
            for (int f = faces; f != 0; f &= f - 1) links |= (long) faces << 6 * Integer.numberOfTrailingZeros(f);
            return links;
        }
    }
}
