package dev.kxnar.bta;

import java.util.Random;

final class VisibilityTests {
    static void run() {
        byte[] air = new byte[4096];
        int[] fifo = new int[4096];
        assert java.util.Arrays.equals(SectionGraphCheck.links(air, 0, fifo), new int[6]);
        // A tunnel cut in two reaches each end without connecting those faces.
        for (int x = 0; x < 16; x++) air[0x880 + x] = 1;
        air[0x888] = 0;
        assert java.util.Arrays.equals(SectionGraphCheck.links(air, 0, fifo), new int[] {1, 2, 0, 0, 0, 0});
        air[0x888] = 1;
        assert java.util.Arrays.equals(SectionGraphCheck.links(air, 0, fifo), new int[] {3, 3, 0, 0, 0, 0});
        java.util.Arrays.fill(air, (byte) 1);
        for (int faces : SectionGraphCheck.links(air, 0, fifo)) assert faces == 63;
        var rng = new Random(508);
        for (int test = 0; test < 4000; test++) {
            int open = 1 + rng.nextInt(100);
            for (int i = 0; i < 4096; i++) air[i] = (byte) (rng.nextInt(100) < open ? 1 : 0);
            var expected = SectionGraphCheck.links(air, 0, fifo);
            var actual = dev.kxnar.bta.mesh.OpeningsProbe.links(air);
            int solid = 0;
            for (byte cell : air) if (cell == 0) solid++;
            // It does not search a section with too few blocks for a wall.
            if (actual == null)
                assert solid < 256 || java.util.Arrays.stream(expected).allMatch(faces -> faces == 63);
            else assert java.util.Arrays.equals(expected, actual);
        }
        System.out.println("Section openings passed");
    }
}
