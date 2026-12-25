package fixture;

import com.sun.management.ThreadMXBean;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.lang.management.ManagementFactory;
import java.security.MessageDigest;
import java.util.HexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.terrain.ChunkRendererMultiDraw;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.world.pos.TilePos;
import org.lwjgl.opengl.GL41;

final class SectionTrial {
    private static void rebuild(ChunkRendererMultiDraw section, boolean priority) {
        section.reset();
        section.setDirty(true);
        if (!section.rebuild(priority)) throw new AssertionError("missing section");
    }

    static void run(Minecraft minecraft, boolean time) throws Exception {
        var world = minecraft.currentWorld;
        var terrain = (TerrainRendererMultiDraw) minecraft.terrainRenderer;
        var tiles = new ObjectArrayList<TileEntity>();
        var section = (ChunkRendererMultiDraw) terrain.createChunkRenderer(world, tiles, -16, 112, 0, 16);
        try {
            rebuild(section, true);
            if (!section.isEmpty() || !tiles.isEmpty()) throw new AssertionError("section setup");
            if (!time) {
                TilePos pos = new TilePos(-9, 114, 8);
                world.setBlockWithNotify(-9, 113, 8, Blocks.STONE.id());
                world.setBlockWithNotify(-9, 114, 8, Blocks.SIGN_POST_PLANKS_OAK.id());
                TileEntity sign = world.getTileEntity(pos);
                for (int i = 0; i < 3; i++) {
                    rebuild(section, i % 2 == 0);
                    if (sign == null || tiles.size() != 1 || tiles.get(0) != sign)
                        throw new AssertionError("sign missing or duplicated");
                }
                world.setBlockWithNotify(-9, 114, 8, 0);
                rebuild(section, false);
                if (!tiles.isEmpty()) throw new AssertionError("stale sign");
                world.setBlockWithNotify(-9, 113, 8, 0);
                rebuild(section, true);
                if (!tiles.isEmpty() || !section.isEmpty()) throw new AssertionError("stale tile geometry");
                System.out.println("FIXTURE sign added retained removed");
                return;
            }
            var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
            for (int pass = 0; pass < 4; pass++) {
                var md = MessageDigest.getInstance("SHA-256");
                GL41.glFinish();
                long alloc = bean.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                for (int i = 0; i < 32768; i++) {
                    rebuild(section, (i & 1) != 0);
                    if (!section.isEmpty() || !tiles.isEmpty()) throw new AssertionError("unexpected geometry");
                    md.update(section.emptyBitSet);
                }
                GL41.glFinish();
                long elapsed = System.nanoTime() - start;
                long used = bean.getCurrentThreadAllocatedBytes() - alloc;
                System.out.println("SECTIONS " + pass + " " + elapsed + " "
                        + HexFormat.of().formatHex(md.digest()) + " allocated=" + used);
            }
        } finally {
            section.delete();
        }
    }
}
