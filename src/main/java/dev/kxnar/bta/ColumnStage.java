package dev.kxnar.bta;

import java.util.Arrays;
import net.minecraft.core.world.chunk.Chunk;

/** Prepared height dependencies for checkForLightGaps. Never skip an edge:
 * it observes the residency of the neighbouring column at commit time. */
public final class ColumnStage {
    public interface Slot {
        ColumnStage btaopt$plan();
        void btaopt$plan(ColumnStage plan);
    }

    private final short[] heights;
    private final short[] changed=new short[16];
    private static long accepted,stale;

    ColumnStage(short[] map) {
        heights=map.clone();
        for (int x=1;x<15;x++) {
            int mask=0;
            for (int z=1;z<15;z++) {
                int i=x+(z<<4),h=heights[i];
                if (h!=heights[i-1] || h!=heights[i+1] || h!=heights[i-16] || h!=heights[i+16])
                    mask|=1<<z;
            }
            changed[x]=(short)mask;
        }
    }

    public int rows(int x) { return changed[x]; }
    boolean matches(short[] actual) { return Arrays.equals(heights,actual); }

    public boolean claim(Chunk c) {
        if (!(c.world.getLightingEngine() instanceof LocalLighting) || c.world.getWorldType().hasCeiling()
                || c.pos.x < -2_000_000 || c.pos.x>=2_000_000 || c.pos.z < -2_000_000 || c.pos.z>=2_000_000
                || !matches(c.heightMap)) {
            stale++;
            return false;
        }
        accepted++;
        return true;
    }
    static String stats() { return "accepted="+accepted+" stale="+stale; }
}
