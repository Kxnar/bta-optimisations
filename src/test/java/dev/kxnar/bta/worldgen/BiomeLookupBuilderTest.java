package dev.kxnar.bta.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.world.biome.data.BiomeRange;
import org.junit.jupiter.api.Test;

/** The table of biomes by climate, against asking every rule in turn. */
class BiomeLookupBuilderTest {
    private static final long ALL = (1L << 50) - 1;
    private static final BiomeLookupBuilder.Rule EVERYWHERE = new BiomeLookupBuilder.Rule(0, ALL, ALL, ALL, ALL);

    @Test
    void marksTheStepsWithinARange() {
        assertEquals(ALL, BiomeLookupBuilder.axis(0, 1));
        assertEquals(0, BiomeLookupBuilder.axis(Double.NaN, 1));
        assertEquals(0, BiomeLookupBuilder.axis(.5, .5));
    }

    @Test
    void leavesUnusualRulesToBta() {
        var withGap = new BiomeLookupBuilder.Rule(1, ALL >>> 1, ALL, ALL, ALL);
        assertNull(BiomeLookupBuilder.prepare(List.of(withGap)));
        assertNull(BiomeLookupBuilder.prepare(Collections.nCopies(65, EVERYWHERE)));
    }

    @Test
    void laterRulesWinInEveryCell() {
        var first = new BiomeRange(.12, Math.nextUp(.3), .16, .76, 0, .82, .4, .96);
        var last = new BiomeRange(.18, .3, .22, .82, .2, .76, Math.nextDown(.5), 1);
        var rules = new ArrayList<>(Collections.nCopies(62, EVERYWHERE));
        rules.add(BiomeLookupBuilder.Rule.of(74, first));
        rules.add(BiomeLookupBuilder.Rule.of(127, last));
        var table = Objects.requireNonNull(BiomeLookupBuilder.prepare(rules));
        byte[] cells = new byte[6250000];
        for (int i = 0; i < 2500; i++) table.copy(i, cells);
        int index = 0;
        for (int v = 0; v < 50; v++)
            for (int a = 0; a < 50; a++)
                for (int h = 0; h < 50; h++)
                    for (int t = 0; t < 50; t++) {
                        double x = t / 50., y = h / 50., z = a / 50., w = v / 50.;
                        int expected = last.contains(x, y, z, w) ? 127 : first.contains(x, y, z, w) ? 74 : 0;
                        assertEquals(expected, cells[index++]);
                    }
    }
}
