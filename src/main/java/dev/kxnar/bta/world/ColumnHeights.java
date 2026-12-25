package dev.kxnar.bta.world;

import dev.kxnar.bta.lighting.SharedLightPages;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.chunk.ChunkSection;

/** BTA's height probe begins at block 254. The sky pass instead starts at 255 and excludes 0. */
public final class ColumnHeights {
    private ColumnHeights() {}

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
                heights[column] = (short) (y + 1);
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
                    if (section.lightData == null) section.lightData = ChunkMemoryPool.page(true);
                    else if (SharedLightPages.unchanged(section, LightLayer.Sky, level)) continue;
                    section.lightData[index] = LightIndexHelper.setSkyLight(section.lightData[index], level);
                }
            }
        }
    }
}
