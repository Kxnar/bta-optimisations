package fixture;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.terrain.ChunkRendererMultiDraw;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL41;

/** Force the general renderer with translucent and fluid cells in otherwise dense sections. */
final class MixedTrial {
    static void run(Minecraft minecraft, boolean timed) throws Exception {
        var terrain = (TerrainRendererMultiDraw) minecraft.terrainRenderer;
        var renderer = (ChunkRendererMultiDraw)
                terrain.createChunkRenderer(minecraft.currentWorld, new ObjectArrayList<>(), -16, 112, -16, 16);
        var part = minecraft.currentWorld.getChunkFromChunkCoords(-1, -1).getSection(7);
        int previous = GL41.glGetInteger(GL41.GL_ARRAY_BUFFER_BINDING);
        short[] blocks = part.blocks;
        byte[] light = part.lightData;
        var data = part.data;
        var old = GameSettings.AMBIENT_OCCLUSION.value;
        var buffer = BufferUtils.createByteBuffer(65536);
        try {
            Random random = new Random(2377);
            short[][] patterns = new short[12][4096];
            part.lightData = new byte[4096];
            random.nextBytes(part.lightData);
            part.data = new ChunkUnsignedByteArray(16, 16, 16);
            random.nextBytes(part.data.data);
            for (int n = 0; n < 12; n++) {
                int base = (n & 2) == 0 ? Blocks.STONE.id() : Blocks.BASALT.id();
                for (int p = 0; p < 4096; p++) {
                    int y = p >> 8;
                    int id = y > 15 - n % 5 ? 0 : base;
                    if (n >= 4 && random.nextInt(32) < n - 3) id = (n >= 8 ? Blocks.DIRT.id() : 0);
                    patterns[n][p] = (short) (id | (random.nextInt(4) << 14));
                }
                patterns[n][1573] = (short) Blocks.GLASS.id();
                patterns[n][1719] = (short) Blocks.FLUID_WATER_STILL.id();
                patterns[n][1940] = (short) Blocks.ICE.id();
            }
            for (int pass = 0; pass < (timed ? 4 : 1); pass++) {
                var trace = new Checks();
                int count = timed ? 192 : 12;
                GL41.glFinish();
                long start = System.nanoTime();
                for (int i = 0; i < count; i++) {
                    GameSettings.AMBIENT_OCCLUSION.value = (i & 1) == 0;
                    part.blocks = patterns[i % patterns.length];
                    renderer.reset();
                    renderer.setDirty(true);
                    if (!renderer.rebuild(true) || renderer.isEmpty())
                        throw new AssertionError("missing mixed geometry");
                    if (i < count - patterns.length) continue;
                    GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, terrain.vertexBuffer.getVbo());
                    for (var entry : renderer.renderListEntries) {
                        byte[] stream = Checks.readVertices(entry, buffer);
                        trace.data.writeInt(stream.length);
                        if (!timed && Boolean.getBoolean("fixture.orderedMeshes")) trace.data.write(stream);
                        else {
                            if (stream.length % 168 != 0) throw new AssertionError("quad alignment");
                            var quads = new byte[stream.length / 168][];
                            for (int q = 0; q < quads.length; q++)
                                quads[q] = Arrays.copyOfRange(stream, q * 168, q * 168 + 168);
                            Arrays.sort(quads, Arrays::compareUnsigned);
                            for (byte[] quad : quads) trace.data.write(quad);
                        }
                    }
                }
                GL41.glFinish();
                long elapsed = System.nanoTime() - start;
                if (timed) System.out.println("MIXED " + pass + " " + elapsed + " " + trace.finish());
                else trace.report("mixed-12");
            }
        } finally {
            part.blocks = blocks;
            part.lightData = light;
            part.data = data;
            GameSettings.AMBIENT_OCCLUSION.value = old;
            renderer.delete();
            GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, previous);
        }
    }
}
