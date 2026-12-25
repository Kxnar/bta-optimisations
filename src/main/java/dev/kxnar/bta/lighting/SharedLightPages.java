package dev.kxnar.bta.lighting;

import dev.kxnar.bta.world.ChunkMemoryPool;
import java.util.Arrays;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;

/**
 * Two light arrays that sections share: one for open sky and one for darkness.
 *
 * Most of the 16 sections of a column are either air above ground or solid rock below it, and all
 * 4096 bytes of their light are the same. They use one of these arrays instead of their own. Whoever
 * wants to write to the light of a section has to call {@link #unshare} first. A section without a light
 * array is something else, and saved differently, so that is left as it is.
 */
public final class SharedLightPages {
    /** Sections have this when the mixin that calls {@link #unshare} before each write is in place. */
    public interface Writable {}

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.sharedLight");
    private static final int PAGE = 4096;
    /** Sky light is in the upper four bits, block light in the lower four. */
    private static final byte OPEN_SKY = (byte) 0xf0;

    private static final byte[] SUNLIT = new byte[PAGE], DARK = new byte[PAGE];

    static {
        Arrays.fill(SUNLIT, OPEN_SKY);
    }

    private static long sharedCount, copiedCount;

    private SharedLightPages() {}

    public static byte[] sunlit() {
        return SUNLIT;
    }

    public static boolean isShared(byte[] page) {
        return page == SUNLIT || page == DARK;
    }

    /** Lets every section of this column that can do so use a shared array. */
    public static void share(Chunk chunk) {
        if (OFF
                || !(chunk.world.getLightingEngine() instanceof LiveLightingEngine)
                || chunk.getClass() != Chunk.class
                || !(chunk.getSection(0) instanceof Writable)) return;
        for (int i = 0; i < 16; i++) {
            ChunkSection section = chunk.getSection(i);
            byte[] own = section.lightData;
            if (own == null || own.length != PAGE || section.getClass() != ChunkSection.class) continue;
            byte[] shared = own[0] == 0 ? DARK : SUNLIT;
            if (Arrays.equals(shared, own)) {
                section.lightData = shared;
                sharedCount++;
            }
        }
    }

    /**
     * Call before setting one block's light. Returns true if the shared array already has that light
     * and nothing needs to be written. Otherwise the section has an array of its own afterwards.
     */
    public static boolean alreadyHas(ChunkSection section, LightLayer layer, int level) {
        byte[] page = section.lightData;
        if (!isShared(page)) return false;
        if (layer == LightLayer.Sky && LightIndexHelper.skyLightFromIndex(page[0]) == level
                || layer == LightLayer.Block && LightIndexHelper.blockLightFromIndex(page[0]) == level) return true;
        unshare(section);
        return false;
    }

    /** Gives a section an array of its own that can be written to. */
    public static void unshare(ChunkSection section) {
        if (isShared(section.lightData)) {
            section.lightData = ChunkMemoryPool.copyPage(section.lightData);
            copiedCount++;
        }
    }

    static String stats() {
        for (int i = 0; i < PAGE; i++)
            if (SUNLIT[i] != OPEN_SKY || DARK[i] != 0) throw new AssertionError("write to a shared light page");
        return " shared_pages=" + sharedCount + " detached_pages=" + copiedCount;
    }
}
