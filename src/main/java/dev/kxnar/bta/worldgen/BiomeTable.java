package dev.kxnar.bta.worldgen;

import java.util.Arrays;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.biome.data.BiomeRange;
import net.minecraft.core.world.biome.data.BiomeRangeMap;

/**
 * Fills BTA's table of the biome for each climate: 50 steps each of temperature, humidity, altitude and variety.
 * BTA compares each of the 6.25 million places with all ranges of all biomes, and the last that fits wins. This
 * goes through the ranges instead, and writes each into the part of the table that it covers.
 */
public final class BiomeTable {
    private BiomeTable() {}

    private static final byte NONE = -1;

    /** Returns false if BTA has to do it, because a biome is unusual or there is a climate without any. */
    public static boolean fill(BiomeRangeMap ranges, int steps, byte[] table) {
        Arrays.fill(table, NONE);
        for (Biome biome : ranges.allBiomes()) {
            int id = Registries.BIOMES.getNumericIdOfItem(biome);
            if (id < 0 || id > Byte.MAX_VALUE) return false;
            for (BiomeRange range : ranges.getRanges(biome)) fill(range, (byte) id, steps, table);
        }
        for (byte id : table) if (id == NONE) return false;
        return true;
    }

    static void fill(BiomeRange range, byte id, int steps, byte[] table) {
        int minTemperature = firstStep(range.getMinTemperature(), steps);
        int maxTemperature = firstStep(range.getMaxTemperature(), steps);
        if (minTemperature >= maxTemperature) return;
        int minHumidity = firstStep(range.getMinHumidity(), steps),
                maxHumidity = firstStep(range.getMaxHumidity(), steps);
        int minAltitude = firstStep(range.getMinAltitude(), steps),
                maxAltitude = firstStep(range.getMaxAltitude(), steps);
        int minVariety = firstStep(range.getMinVariety(), steps), maxVariety = firstStep(range.getMaxVariety(), steps);
        for (int variety = minVariety; variety < maxVariety; variety++)
            for (int altitude = minAltitude; altitude < maxAltitude; altitude++)
                for (int humidity = minHumidity; humidity < maxHumidity; humidity++) {
                    int row = ((variety * steps + altitude) * steps + humidity) * steps;
                    Arrays.fill(table, row + minTemperature, row + maxTemperature, id);
                }
    }

    /** The first step that is not below the limit, which itself belongs to the higher range. */
    private static int firstStep(double limit, int steps) {
        int step = 0;
        while (step < steps && (double) step / steps < limit) step++;
        return step;
    }
}
