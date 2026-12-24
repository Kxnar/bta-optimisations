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

final class FluidTrial {
    private record Surface(short[] ids, ChunkUnsignedByteArray data, byte[] light) {}

    static void run(Minecraft minecraft, boolean timed) throws Exception {
        var world = minecraft.currentWorld;
        var terrain = (TerrainRendererMultiDraw) minecraft.terrainRenderer;
        var renderer =
                (ChunkRendererMultiDraw) terrain.createChunkRenderer(world, new ObjectArrayList<>(), -16, 112, 0, 16);
        var section = world.getChunkFromChunkCoords(-1, 0).getSection(7);
        var seam = world.getChunkFromChunkCoords(0, 0).getSection(7);
        short[] old = section.blocks, other = seam.blocks;
        var oldData = section.data;
        byte[] oldLight = section.lightData;
        var biome = GameSettings.BIOME_WATER.value;
        int previous = GL41.glGetInteger(GL41.GL_ARRAY_BUFFER_BINDING);
        var random = new Random(3133L);
        int[] fluids = {
            Blocks.FLUID_WATER_STILL.id(),
            Blocks.FLUID_WATER_FLOWING.id(),
            Blocks.FLUID_LAVA_STILL.id(),
            Blocks.FLUID_LAVA_FLOWING.id(),
            Blocks.FLUID_ACID_STILL.id(),
            Blocks.FLUID_ACID_FLOWING.id()
        };
        var patterns = new Surface[24];
        for (int i = 0; i < patterns.length; i++) {
            short[] cells = new short[4096];
            byte[] lights = new byte[4096];
            var data = new ChunkUnsignedByteArray(16, 16, 16);
            if (i < 6) Arrays.fill(lights, (byte) 0xf0);
            else random.nextBytes(lights);
            for (int j = 0; j < 256; j++) {
                if (i >= 18 && (j % 7) == 0) continue;
                int k = j + (i >= 12 && i < 18 ? 15 : 4) * 256;
                cells[k] = (short) fluids[i % 6];
                if (i >= 6) data.data[k] = (byte) (j & 15);
                if (i >= 18 && j % 4 == 0) cells[k + 256] = cells[k];
            }
            patterns[i] = new Surface(cells, data, lights);
        }
        var buf = BufferUtils.createByteBuffer(131072);
        try {
            seam.blocks = new short[4096];
            for (int z = 0; z < 16; z++) {
                seam.blocks[1024 + 16 * z] = (short) ((z & 1) == 0 ? Blocks.ICE.id() : Blocks.FLUID_WATER_STILL.id());
            }
            for (int pass = 0; pass < (timed ? 4 : 1); pass++) {
                var trace = new Checks();
                GL41.glFinish();
                long start = System.nanoTime();
                int count = timed ? 384 : 24;
                long total = 0;
                for (int i = 0; i < count; i++) {
                    var pattern = patterns[i % patterns.length];
                    section.blocks = pattern.ids;
                    section.lightData = pattern.light;
                    section.data = pattern.data;
                    GameSettings.BIOME_WATER.value = (i & 2) == 0;
                    renderer.reset();
                    renderer.setDirty(true);
                    if (!renderer.rebuild(true) || renderer.isEmpty()) throw new AssertionError("empty fluid surface");
                    if (i < count - patterns.length) continue;
                    GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, terrain.vertexBuffer.getVbo());
                    for (var entry : renderer.renderListEntries) {
                        byte[] bytes = Checks.readVertices(entry, buf);
                        trace.data.writeInt(bytes.length);
                        trace.data.write(bytes);
                        total += bytes.length;
                    }
                }
                GL41.glFinish();
                long elapsed = System.nanoTime() - start;
                if (total < 500000) throw new AssertionError("missing fluid draws");
                if (timed)
                    System.out.println("FLUIDS " + pass + " " + elapsed + " " + trace.finish() + " bytes=" + total);
                else trace.report("fluids-24");
            }
        } finally {
            section.blocks = old;
            section.lightData = oldLight;
            section.data = oldData;
            seam.blocks = other;
            GameSettings.BIOME_WATER.value = biome;
            renderer.delete();
            GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, previous);
        }
    }
}
