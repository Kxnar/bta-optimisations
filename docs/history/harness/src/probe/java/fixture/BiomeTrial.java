package fixture;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import net.minecraft.core.world.biome.data.BiomeRangeLookup;
import net.minecraft.core.world.biome.data.BiomeRangeMap;
import net.minecraft.core.world.biome.provider.BiomeProviderOverworld;

final class BiomeTrial {
    static void run() throws Exception {
        var field = BiomeProviderOverworld.class.getDeclaredField("brm");
        field.setAccessible(true);
        var ranges = (BiomeRangeMap) field.get(null);
        byte[] original = (byte[]) Scenario.field(Scenario.field(ranges, "lookup"), "lookup");
        for (int i = 0; i < 4; i++) {
            long start = System.nanoTime();
            var table = new BiomeRangeLookup(ranges, 50);
            long elapsed = System.nanoTime() - start;
            byte[] cells = (byte[]) Scenario.field(table, "lookup");
            if (cells.length != 6250000 || !Arrays.equals(original, cells)) throw new AssertionError("table drift");
            System.out.println("BIOMES " + i + " " + elapsed + " "
                    + HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(cells)));
        }
    }
}
