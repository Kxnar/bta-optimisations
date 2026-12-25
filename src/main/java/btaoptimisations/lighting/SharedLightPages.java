package btaoptimisations.lighting;

import btaoptimisations.world.ChunkMemoryPool;
import java.util.Arrays;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;

/**
 * Two light arrays that many sections share: one for open sky and one for darkness. Most sections are air above the ground
 * or solid rock below it, with the same light everywhere, so this saves 4 KB for each.
 *
 * <p>Call {@link #unshare} before writing to the light of a section. A section whose light array is null is saved
 * differently in BTA, so null must stay null.
 */
public final class SharedLightPages {
    /** Sections implement this if the mixin that calls {@link #unshare} before each write has been applied. */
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

    /** Replaces the light arrays of a column by shared ones where they are equal. */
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
     * Call this before setting the light of a block. If it returns true, the shared array already has that light and there
     * is nothing to write. Otherwise the section has its own array afterwards.
     */
    public static boolean alreadyHas(ChunkSection section, LightLayer layer, int level) {
        byte[] page = section.lightData;
        if (!isShared(page)) return false;
        if (layer == LightLayer.Sky && LightIndexHelper.skyLightFromIndex(page[0]) == level
                || layer == LightLayer.Block && LightIndexHelper.blockLightFromIndex(page[0]) == level) return true;
        unshare(section);
        return false;
    }

    /** Gives a section its own array if it uses a shared one. */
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
