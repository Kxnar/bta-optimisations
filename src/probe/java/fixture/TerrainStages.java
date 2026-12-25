package fixture;

import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkGeneratorOverworld;
import net.minecraft.core.world.generate.chunk.perlin.overworld.DensityGeneratorOverworld;

/** Compare before, between and after the two river modifiers on a private generator. */
public final class TerrainStages {
    private static final ThreadLocal<TerrainStages> active = new ThreadLocal<>();
    private final Checks trace = new Checks();
    private int stages;

    private TerrainStages() throws Exception {}

    public static void capture(double[] field) {
        var owner = active.get();
        if (owner == null) return;
        owner.stages++;
        try {
            for (double d : field) owner.trace.data.writeLong(Double.doubleToRawLongBits(d));
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }

    static void run(Minecraft minecraft) throws Exception {
        int[] axis = {-2000000, -1999999, -33, -32, -1, 0, 31, 32, 1999999, 2000000};
        var sample = new TerrainStages();
        var chunks = new TerrainCheck();
        var gen = new ChunkGeneratorOverworld(minecraft.currentWorld);
        var density = new DensityGeneratorOverworld(minecraft.currentWorld);
        for (int i = 0; i < axis.length; i++)
            for (int j = 0; j < 3; j++) {
                var chunk = gen.generate(axis[i], axis[(axis.length - 1 - i + 3 * j) % axis.length]);
                chunks.state(chunk);
                active.set(sample);
                try {
                    density.generateDensityMap(chunk);
                } finally {
                    active.remove();
                }
            }
        if (sample.stages != 90) throw new AssertionError("missing river stages " + sample.stages);
        sample.trace.report("rivers-90");
        System.out.println("CHECK boundary-30 " + chunks.finish());
    }
}
