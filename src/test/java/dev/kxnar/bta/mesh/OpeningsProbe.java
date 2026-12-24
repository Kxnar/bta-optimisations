package dev.kxnar.bta.mesh;

import java.util.Arrays;

/** Runs the mesher's search on cells in the order x, z, y, with faces in that order too. Null if it says that everything is open. */
public final class OpeningsProbe {
    private OpeningsProbe() {}

    private static final SectionOpenings.Search SEARCH = new SectionOpenings.Search();
    private static final int[] FACE = {0, 1, 4, 5, 2, 3};

    public static int[] links(byte[] cells) {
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
            for (int b = 0; b < 6; b++) if ((faces >>> 6 * FACE[a] + FACE[b] & 1) != 0) result[a] |= 1 << b;
        return result;
    }
}
