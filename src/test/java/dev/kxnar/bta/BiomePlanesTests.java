package dev.kxnar.bta;

import dev.kxnar.bta.worldgen.BiomeLookupBuilder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.world.biome.data.BiomeRange;

final class BiomePlanesTests {
    static void run() {
        long all = (1L << 50) - 1;
        assert BiomeLookupBuilder.axis(0, 1) == all;
        assert BiomeLookupBuilder.axis(Double.NaN, 1) == 0;
        assert BiomeLookupBuilder.axis(.5, .5) == 0;
        var full = new BiomeLookupBuilder.Rule(0, all, all, all, all);
        var small = new BiomeLookupBuilder.Rule(1, all >>> 1, all, all, all);
        assert BiomeLookupBuilder.prepare(List.of(small)) == null;
        assert BiomeLookupBuilder.prepare(Collections.nCopies(65, full)) == null;
        var first = new BiomeRange(.12, Math.nextUp(.3), .16, .76, 0, .82, .4, .96);
        var last = new BiomeRange(.18, .3, .22, .82, .2, .76, Math.nextDown(.5), 1);
        var rules = new ArrayList<>(Collections.nCopies(62, full));
        rules.add(BiomeLookupBuilder.Rule.of(74, first));
        rules.add(BiomeLookupBuilder.Rule.of(127, last));
        var plan = Objects.requireNonNull(BiomeLookupBuilder.prepare(rules));
        byte[] cells = new byte[6250000];
        for (int i = 0; i < 2500; i++) plan.copy(i, cells);
        int index = 0;
        for (int v = 0; v < 50; v++)
            for (int a = 0; a < 50; a++)
                for (int h = 0; h < 50; h++)
                    for (int t = 0; t < 50; t++) {
                        double x = t / 50., y = h / 50., z = a / 50., w = v / 50.;
                        int expected = last.contains(x, y, z, w) ? 127 : first.contains(x, y, z, w) ? 74 : 0;
                        if (cells[index++] != expected) throw new AssertionError("biome ordering");
                    }
        System.out.println("6,250,000 biome cells, overlaps, sign bit, bounds and gap fallback passed");
    }
}
