package fixture;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.terrain.ChunkRendererMultiDraw;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.ChunkSection;
import org.lwjgl.opengl.GL41;

public final class MeshTrial {
    public static final boolean ENABLED = Boolean.getBoolean("fixture.meshTrial");
    public static final boolean TRANSFER = Boolean.getBoolean("fixture.transferTrial");
    public static final boolean ADAPTIVE = Boolean.getBoolean("fixture.adaptiveTrial");
    public static final boolean PACKED = Boolean.getBoolean("fixture.packedTrial");
    public static boolean bypass, compact, active;
    public static int decisions;
    public static int committed;

    private MeshTrial() {}

    static void measure(Minecraft minecraft) {
        var terrain = (TerrainRendererMultiDraw) minecraft.terrainRenderer;
        var renderer = (ChunkRendererMultiDraw)
                terrain.createChunkRenderer(minecraft.currentWorld, new ObjectArrayList<>(), -16, 96, 0, 16);
        ChunkSection section =
                minecraft.currentWorld.getChunkFromChunkCoords(-1, 0).getSection(6);
        short[] saved = section.blocks;
        byte[] illumination = section.lightData;
        var rng = new Random(10981);
        int[] materials = {Blocks.GRANITE.id(), Blocks.STONE.id(), Blocks.DIRT.id(), Blocks.BASALT.id()};
        short[][] patterns = new short[8][4096];
        for (int k = 0; k < patterns.length; k++) {
            for (int cell = 0; cell < 4096; cell++) {
                int y = cell >> 8;
                int height = 5 + ((cell & 15) >> 1) + (cell >> 6 & 3);
                if (y < height && (k < 4 || rng.nextInt(16) != 0))
                    patterns[k][cell] = (short) materials[rng.nextInt(materials.length)];
            }
        }
        section.lightData = new byte[4096];
        rng.nextBytes(section.lightData);
        try {
            for (char mode : UploadTrial.ORDER.toCharArray()) {
                bypass = !ADAPTIVE && !PACKED && !TRANSFER && mode == 'A';
                compact = (ADAPTIVE || PACKED || TRANSFER) && mode == 'B';
                active = true;
                decisions = 0;
                committed = 0;
                long bytes = 0;
                GL41.glFinish();
                long start = System.nanoTime();
                for (int i = 0; i < 192; i++) {
                    section.blocks = patterns[i % patterns.length];
                    renderer.reset();
                    renderer.setDirty(true);
                    if (!renderer.rebuild(true)) throw new AssertionError("mesh rejected");
                    for (var entry : renderer.renderListEntries) if (entry != null) bytes += entry.size;
                }
                GL41.glFinish();
                System.out.println(
                        "MESH-TRIAL " + mode + " " + (System.nanoTime() - start) + " " + bytes + " " + committed);
                if (bytes == 0 || bypass != (committed == 0)) throw new AssertionError("worker state");
                if (TRANSFER) {
                    if (committed < 160 || committed > 192 || (compact ? decisions != committed : decisions != 0))
                        throw new AssertionError("incomplete GPU comparison " + committed + "/" + decisions);
                    System.out.println("TRANSFER accepted=" + decisions);
                }
                if (ADAPTIVE) {
                    if (committed != 192 || decisions != 192) throw new AssertionError("missing adaptive job");
                    System.out.println("SPLIT decisions=" + decisions + " adaptive=" + compact);
                }
                if (PACKED) {
                    if (decisions != 192 || committed < 160 || committed > 192)
                        throw new AssertionError("incomplete section trial");
                    System.out.println("PACKED decisions=" + decisions + " compact=" + compact);
                }
            }
        } finally {
            active = bypass = compact = false;
            renderer.delete();
            section.blocks = saved;
            section.lightData = illumination;
        }
    }
}
