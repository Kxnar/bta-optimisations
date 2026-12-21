package dev.kxnar.bta;

import net.minecraft.core.util.helper.LightIndexHelper;
import java.util.concurrent.*;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.block.Blocks;

/** BTA's height probe begins at block 254. The sky pass instead starts at 255 and excludes 0. */
public final class Columns {
    private Columns() {}
    private static final ThreadPoolExecutor SKY=new ThreadPoolExecutor(0,1,3,TimeUnit.SECONDS,
            new SynchronousQueue<>(),r->{
                var t=new Thread(null,r,"BTA initial skylight",0,false);
                t.setDaemon(true);
                return t;
            });

    /** Only at the last step of ChunkGenerator.generate, before the new chunk
     * escapes. Block arrays are frozen through the join. Live relights and
     * any pre-existing light bytes stay on the normal path. */
    public static boolean initial(Chunk chunk) {
        if (chunk.getClass()!=Chunk.class || chunk.isLoaded || chunk.world.getWorldType().hasCeiling()) return false;
        short[][] cells=new short[16][];
        for (int i=0;i<16;i++) {
            var section=chunk.getSection(i);
            if (section.getClass()!=ChunkSection.class || section.lightData!=null) return false;
            cells[i]=section.blocks;
        }
        int[] opacity=Blocks.lightBlock;
        boolean shared=SharedLight.enabled(chunk);
        CompletableFuture<byte[][]> work;
        try { work=CompletableFuture.supplyAsync(()->initialSky(cells,opacity,shared),SKY); }
        catch (RejectedExecutionException busy) { return false; }
        try { chunk.recalcHeightmapOnly(); }
        finally { work.join(); }
        var result=work.join();
        for (int i=0;i<16;i++) chunk.getSection(i).lightData=result[i];
        chunk.isModified=true;
        return true;
    }

    static byte[][] initialSky(short[][] cells,int[] opacity) {
        return initialSky(cells,opacity,false);
    }

    private static byte[][] initialSky(short[][] cells,int[] opacity,boolean shared) {
        byte[][] result=new byte[16][];
        int top=15;
        while (top>0 && cells[top]==null && opacity[0]==0) {
            if (shared) { result[top--]=SharedLight.sunlight(); continue; }
            byte[] page=new byte[4096];
            java.util.Arrays.fill(page,(byte)0xf0);
            result[top--]=page;
        }
        for (int column=0;column<256;column++) {
            int level=15;
            for (int y=16*top+15;y>0;y--) {
                int section=y>>4,offset=(y&15)<<8|column;
                short[] blocks=cells[section];
                level-=opacity[blocks==null?0:blocks[offset]&0x3fff];
                if (level<=0) break;
                if (result[section]==null) result[section]=new byte[4096];
                result[section][offset]=(byte)(level<<4);
            }
        }
        return result;
    }

    public static int heights(ChunkSection[] sections, int[] opacity, short[] heights) {
        int total = 0;
        for (int x = 0; x < 16; ++x) {
            for (int column = x; column < 256; column += 16) {
                int y = 254;
                while (y >= 0) {
                    short[] cells = sections[y >> 4].blocks;
                    if (cells == null && opacity[0] == 0) {
                        y = (y & ~15) - 1;
                        continue;
                    }
                    int id = cells == null ? 0 : cells[((y & 15) << 8) | column] & 0x3fff;
                    if (opacity[id] != 0) break;
                    y--;
                }
                heights[column] = (short)(y + 1);
                total += y + 1;
            }
        }
        return total / 256;
    }

    public static void sky(ChunkSection[] sections, int[] opacity) {
        for (int x = 0; x < 16; ++x) {
            for (int column = x; column < 256; column += 16) {
                int level = 15;
                for (int y = 255; y > 0; --y) {
                    ChunkSection section = sections[y >> 4];
                    int index = ((y & 15) << 8) | column;
                    int id = section.blocks == null ? 0 : section.blocks[index] & 0x3fff;
                    level -= opacity[id];
                    // Dark cells retain their previous bytes, including block light.
                    if (level <= 0) break;
                    if (section.lightData == null) section.lightData = new byte[4096];
                    else if (SharedLight.unchanged(section,net.minecraft.core.enums.LightLayer.Sky,level)) continue;
                    section.lightData[index] = LightIndexHelper.setSkyLight(section.lightData[index], level);
                }
            }
        }
    }
}
