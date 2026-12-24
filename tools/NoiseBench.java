import dev.kxnar.bta.worldgen.PerlinNoise;
import java.util.Arrays;
import java.util.Random;

/** Isolate the 3D density kernel. Run in a fresh JVM for each build. */
public final class NoiseBench {
    public static void main(String[] args) {
        Random random = new Random(541);
        int[][] permutations = new int[16][512];
        for (int[] p : permutations) {
            for (int i = 0; i < 256; i++) p[i] = i;
            for (int i = 0; i < 256; i++) {
                int j = i + random.nextInt(256 - i);
                int value = p[i];
                p[i] = p[j];
                p[j] = value;
                p[i + 256] = p[i];
            }
        }

        double[] out = new double[5 * 33 * 5];
        for (int run = 0; run < 9; run++) {
            Arrays.fill(out, 0);
            long start = System.nanoTime();
            for (int chunk = 0; chunk < 512; chunk++) {
                for (int octave = 0; octave < 16; octave++) {
                    double scale = 684.412 / (1 << octave);
                    PerlinNoise.addRegion(
                            permutations[octave],
                            21.5,
                            105.111,
                            79.439,
                            false,
                            false,
                            false,
                            out,
                            (chunk % 32 - 16) * 4,
                            0,
                            (chunk / 32 - 8) * 4,
                            5,
                            33,
                            5,
                            scale,
                            scale,
                            scale,
                            1 << octave);
                }
            }
            long elapsed = System.nanoTime() - start;
            int hash = Arrays.hashCode(out);
            if (hash != 1801191105) throw new AssertionError("Unexpected noise checksum " + hash);
            System.out.println(run + "," + elapsed + "," + hash);
        }
    }
}
