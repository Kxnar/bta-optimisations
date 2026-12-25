package dev.kxnar.bta;

import dev.kxnar.bta.worldgen.BaseTerrain;
import java.util.Arrays;
import java.util.Random;

final class BaseTerrainTests {
    static void run() {
        Random seeds = new Random(0x1462);
        for (int i = 0; i < 128; ++i) {
            long seed = switch (i) {
                case 0 -> Long.MIN_VALUE;
                case 1 -> Long.MAX_VALUE;
                case 2 -> -1;
                case 3 -> 0;
                default -> seeds.nextLong();
            };
            var local = new BaseTerrain.FloorRandom(seed);
            var serial = new Random(seed);
            for (int j = 0; j < 65536; ++j) assert local.next() == serial.nextInt(5);
        }
        for (int height : new int[] {128, 256}) {
            var layout = new BaseTerrain.Layout(null, -534, 108, 0, height, height / 2, 9, 1, 7);
            var density = new double[25 * (height / 8 + 1)];
            for (double d : new double[] {-1, -0.0, 0.0, Double.MIN_VALUE, 1}) {
                Arrays.fill(density, d);
                var layers = new BaseTerrain.Layers(layout, density);
                var serial = new Random(-534L * 341873128712L + 108L * 132897987541L);
                int[] counts = new int[16];
                for (int bx = 0; bx < 16; bx += 4)
                    for (int bz = 0; bz < 16; bz += 4)
                        for (int y = 0; y < height; y++)
                            for (int x = bx; x < bx + 4; x++)
                                for (int z = bz; z < bz + 4; z++) {
                                    int id = y <= serial.nextInt(5) ? 7 : d > 0 ? 1 : y < height / 2 ? 9 : 0;
                                    var cells = layers.blocks[y >> 4];
                                    assert id == (cells == null ? 0 : cells[(y % 16) * 256 + z * 16 + x]);
                                    if (id != 0) counts[y >> 4]++;
                                }
                assert Arrays.equals(layers.counts, counts);
                for (int i = 0; i < 16; i++) assert (layers.blocks[i] == null) == (counts[i] == 0);
            }
        }
        System.out.println("8,388,608 Java floor draws, signed zero, heights and sparse section counts passed");
    }
}
