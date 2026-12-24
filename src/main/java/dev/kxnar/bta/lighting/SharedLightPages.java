package dev.kxnar.bta.lighting;

import dev.kxnar.bta.world.ChunkMemoryPool;
import java.util.Arrays;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;

/** Intern only the two exact, common 4 KiB light pages. A null page is
 * distinct on disk. No partial page or gameplay-owned block data is shared. */
public final class SharedLightPages {
    public interface Writable {}

    private static final byte[] SUN = new byte[4096], BLACK = new byte[4096];
    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.sharedLight");

    static {
        Arrays.fill(SUN, (byte) 0xf0);
    }

    private static long shared, copies;

    static boolean enabled(Chunk c) {
        return !OFF
                && c.world.getLightingEngine() instanceof LiveLightingEngine
                && c.getClass() == Chunk.class
                && c.getSection(0) instanceof Writable;
    }

    public static boolean shared(byte[] page) {
        return page == SUN || page == BLACK;
    }

    public static byte[] sunlight() {
        return SUN;
    }

    public static void accept(Chunk c) {
        if (!enabled(c)) return;
        for (int i = 0; i < 16; i++) {
            var section = c.getSection(i);
            byte[] data = section.lightData;
            if (data == null || data.length != 4096 || section.getClass() != ChunkSection.class) continue;
            byte[] page = data[0] == 0 ? BLACK : SUN;
            if (Arrays.equals(page, data)) {
                section.lightData = page;
                shared++;
            }
        }
    }

    public static boolean unchanged(ChunkSection section, LightLayer layer, int value) {
        byte[] page = section.lightData;
        if (page != SUN && page != BLACK) return false;
        if (layer == LightLayer.Sky && LightIndexHelper.skyLightFromIndex(page[0]) == value
                || layer == LightLayer.Block && LightIndexHelper.blockLightFromIndex(page[0]) == value) return true;
        write(section);
        return false;
    }

    public static void write(ChunkSection s) {
        if (s.lightData == SUN || s.lightData == BLACK) {
            s.lightData = ChunkMemoryPool.copy(s.lightData);
            copies++;
        }
    }

    static String stats() {
        for (int i = 0; i < 4096; i++)
            if (SUN[i] != (byte) 0xf0 || BLACK[i] != 0) throw new AssertionError("write to a shared light page");
        return " shared_pages=" + shared + " detached_pages=" + copies;
    }
}
