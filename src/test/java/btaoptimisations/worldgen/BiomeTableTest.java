package btaoptimisations.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;
import net.minecraft.core.world.biome.data.BiomeRange;
import org.junit.jupiter.api.Test;

/** The table of biomes by climate, against asking every range in turn. */
class BiomeTableTest {
    private static final int STEPS = 10;

    @Test
    void theLastRangeThatFitsWins() {
        var random = new Random(4);
        var ranges = new BiomeRange[40];
        for (int i = 0; i < ranges.length; i++) ranges[i] = randomRange(random);
        var table = new byte[STEPS * STEPS * STEPS * STEPS];
        for (int i = 0; i < ranges.length; i++) BiomeTable.fill(ranges[i], (byte) (i + 1), STEPS, table);

        int place = 0;
        for (int variety = 0; variety < STEPS; variety++)
            for (int altitude = 0; altitude < STEPS; altitude++)
                for (int humidity = 0; humidity < STEPS; humidity++)
                    for (int temperature = 0; temperature < STEPS; temperature++) {
                        int expected = 0;
                        for (int i = 0; i < ranges.length; i++)
                            if (ranges[i].contains(
                                    share(temperature), share(humidity), share(altitude), share(variety)))
                                expected = i + 1;
                        assertEquals(expected, table[place++]);
                    }
    }

    private static double share(int step) {
        return (double) step / STEPS;
    }

    private static BiomeRange randomRange(Random random) {
        double[] limits = new double[8];
        for (int i = 0; i < 8; i++) {
            // Many limits are exactly on a step, or as near to one as a double can be.
            limits[i] = share(random.nextInt(STEPS + 1));
            int kind = random.nextInt(4);
            if (kind == 0) limits[i] = Math.nextUp(limits[i]);
            if (kind == 1) limits[i] = Math.nextDown(limits[i]);
            if (kind == 2) limits[i] += random.nextDouble() / STEPS;
        }
        return new BiomeRange(limits[0], limits[1], limits[2], limits[3], limits[4], limits[5], limits[6], limits[7]);
    }
}
