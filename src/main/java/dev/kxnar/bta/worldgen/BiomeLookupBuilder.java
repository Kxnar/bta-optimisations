package dev.kxnar.bta.worldgen;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.biome.data.BiomeRange;
import net.minecraft.core.world.biome.data.BiomeRangeMap;

/** Compile one ordered list of immutable ranges for a single 50^4 table build. */
public final class BiomeLookupBuilder {
    private static final int SIDE = 50, PLANE = SIDE * SIDE;
    private final byte[][] slices;

    private BiomeLookupBuilder(byte[][] data) {
        slices = data;
    }

    // Use the same floating division and half-open tests as BiomeRange.contains.
    public static long axis(double lo, double hi) {
        long bits = 0;
        for (int i = 0; i < SIDE; i++) {
            double sample = (double) i / SIDE;
            if (sample >= lo && sample < hi) bits |= 1L << i;
        }
        return bits;
    }

    public record Rule(int id, long t, long h, long a, long v) {
        public static Rule of(int id, BiomeRange r) {
            return new Rule(
                    id,
                    axis(r.getMinTemperature(), r.getMaxTemperature()),
                    axis(r.getMinHumidity(), r.getMaxHumidity()),
                    axis(r.getMinAltitude(), r.getMaxAltitude()),
                    axis(r.getMinVariety(), r.getMaxVariety()));
        }
    }

    public static BiomeLookupBuilder prepare(BiomeRangeMap ranges) {
        var rules = new ArrayList<Rule>();
        for (Biome biome : ranges.allBiomes()) {
            if (biome == null) return null;
            int id = Registries.BIOMES.getNumericIdOfItem(biome);
            if (id < 0 || id > 127) return null;
            for (BiomeRange range : ranges.getRanges(biome)) {
                if (range == null || rules.size() >= 64) return null;
                rules.add(Rule.of(id, range));
            }
        }
        return prepare(rules);
    }

    public static BiomeLookupBuilder prepare(List<Rule> rules) {
        if (rules.size() > 64) return null;
        var table = new byte[PLANE][];
        var known = new HashMap<Long, byte[]>();
        for (int v = 0; v < SIDE; v++)
            for (int a = 0; a < SIDE; a++) {
                long selected = 0;
                for (int i = 0; i < rules.size(); i++) {
                    Rule r = rules.get(i);
                    if ((r.v & 1L << v) != 0 && (r.a & 1L << a) != 0) selected |= 1L << i;
                }
                byte[] plane = known.get(selected);
                if (plane == null) {
                    if (known.size() >= 128) return null;
                    plane = new byte[PLANE];
                    Arrays.fill(plane, (byte) -1);
                    for (long bits = selected; bits != 0; bits &= bits - 1) {
                        Rule r = rules.get(Long.numberOfTrailingZeros(bits));
                        for (long h = r.h; h != 0; h &= h - 1) {
                            int row = Long.numberOfTrailingZeros(h) * SIDE;
                            for (long t = r.t; t != 0; t &= t - 1)
                                plane[row + Long.numberOfTrailingZeros(t)] = (byte) r.id;
                        }
                    }
                    // Do not publish any row if Java would have a gap to diagnose.
                    for (byte id : plane) if (id < 0) return null;
                    known.put(selected, plane);
                }
                table[v * SIDE + a] = plane;
            }
        if (Boolean.getBoolean("btaopt.audit"))
            System.out.println("AUDIT biome slices=" + known.size() + " total=" + table.length);
        return new BiomeLookupBuilder(table);
    }

    public void copy(int index, byte[] dest) {
        System.arraycopy(slices[index], 0, dest, index * PLANE, PLANE);
    }
}
