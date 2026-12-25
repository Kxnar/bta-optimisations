package btaoptimisations.mesh;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Which sides of a section light can get through to which others, against following every opening block by block. */
class SectionOpeningsTest {
    // Here cells are in the order x, z, y, and faces are west, east, north, south, down, up.
    private static final int[] STEP = {-1, 1, -16, 16, -256, 256};
    private static final int[] FACE = new int[4096];

    static {
        for (int i = 0; i < 4096; i++)
            for (int axis = 0; axis < 3; axis++) {
                int coordinate = (i >> (axis * 4)) & 15;
                if (coordinate == 0) FACE[i] |= 1 << (2 * axis);
                if (coordinate == 15) FACE[i] |= 2 << (2 * axis);
            }
    }

    /** For each side a bit for every side that is connected with it. A cell is 1 if light passes through. */
    private static int[] expected(byte[] cells) {
        int[] todo = new int[4096];
        int[] exits = new int[6];
        int free = 0;
        for (int i = 0; i < 4096; i++) free += cells[i];
        if (free == 4096) Arrays.fill(exits, 63);
        if (free == 4096 || free == 0) return exits;
        BitSet seen = new BitSet(4096);
        for (int i = 0; i < 4096; i++) {
            if (FACE[i] == 0 || cells[i] == 0 || seen.get(i)) continue;
            seen.set(i);
            int n = 1, faces = 0;
            todo[0] = i;
            for (int j = 0; j < n; j++) {
                int p = todo[j];
                faces |= FACE[p];
                for (int d = 0; d < 6; d++) {
                    if ((FACE[p] & (1 << d)) != 0) continue;
                    int next = p + STEP[d];
                    if (cells[next] != 0 && !seen.get(next)) {
                        seen.set(next);
                        todo[n++] = next;
                    }
                }
            }
            for (int d = 0; d < 6; d++) if ((faces & (1 << d)) != 0) exits[d] |= faces;
        }
        return exits;
    }

    private static final SectionOpenings.Search SEARCH = new SectionOpenings.Search();
    /** The mesher's number of each face. */
    private static final int[] MESHER_FACE = {0, 1, 4, 5, 2, 3};

    /** What the mesher finds, or null if it says that everything is open. */
    private static int[] actual(byte[] cells) {
        int solid = 4096;
        Arrays.fill(SEARCH.clear, 0);
        for (int i = 0; i < 4096; i++)
            if (cells[i] != 0) {
                SEARCH.clear[i >> 4] |= 1 << (i & 15);
                solid--;
            }
        long faces = SEARCH.run(solid);
        if (faces == SectionOpenings.ALL) return null;
        int[] result = new int[6];
        for (int a = 0; a < 6; a++)
            for (int b = 0; b < 6; b++)
                if ((faces >>> 6 * MESHER_FACE[a] + MESHER_FACE[b] & 1) != 0) result[a] |= 1 << b;
        return result;
    }

    /** The comparison itself, on cases that are easy to check by hand. */
    @Test
    void aTunnelConnectsItsEndsUnlessItIsBlocked() {
        byte[] cells = new byte[4096];
        assertArrayEquals(new int[6], expected(cells));
        for (int x = 0; x < 16; x++) cells[0x880 + x] = 1;
        cells[0x888] = 0;
        assertArrayEquals(new int[] {1, 2, 0, 0, 0, 0}, expected(cells));
        cells[0x888] = 1;
        assertArrayEquals(new int[] {3, 3, 0, 0, 0, 0}, expected(cells));
        Arrays.fill(cells, (byte) 1);
        assertArrayEquals(new int[] {63, 63, 63, 63, 63, 63}, expected(cells));
    }

    @Test
    void findsTheSameConnections() {
        byte[] cells = new byte[4096];
        var random = new Random(508);
        for (int test = 0; test < 4000; test++) {
            int open = 1 + random.nextInt(100);
            for (int i = 0; i < 4096; i++) cells[i] = (byte) (random.nextInt(100) < open ? 1 : 0);
            var expected = expected(cells);
            var actual = actual(cells);
            int solid = 0;
            for (byte cell : cells) if (cell == 0) solid++;
            // It does not search a section with too few blocks for a wall.
            if (actual == null)
                assertTrue(solid < 256 || Arrays.stream(expected).allMatch(faces -> faces == 63));
            else assertArrayEquals(expected, actual);
        }
    }
}
