package dev.kxnar.bta.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;
import org.junit.jupiter.api.Test;

/** Sections as a server sends them, against BTA's own methods. */
class SectionPacketCodecTest {
    /** The three lowest bits say whether there are blocks, data and light. */
    private static ChunkSection make(int mask, int seed) {
        var random = new Random(seed);
        var section = new ChunkSection(null, 4);
        if ((mask & 1) != 0) {
            section.blocks = new short[4096];
            for (int i = 0; i < 4096; i++) section.blocks[i] = (short) random.nextInt();
        }
        if ((mask & 2) != 0) {
            section.data = new ChunkUnsignedByteArray(16, 16, 16);
            random.nextBytes(section.data.data);
        }
        if ((mask & 4) != 0) random.nextBytes(section.lightData = new byte[4096]);
        random.nextBytes(section.biome);
        return section;
    }

    @Test
    void readsAndWritesLikeBta() {
        for (int source = 0; source < 8; source++)
            for (int target = 0; target < 8; target++)
                for (int offset = 0; offset < 4; offset++) {
                    var input = make(source, source * 17 + offset);
                    byte[] expected = new byte[16907], actual = new byte[16907];
                    Arrays.fill(actual, (byte) 55);
                    Arrays.fill(expected, (byte) 55);
                    int end = input.getChunkSectionData(expected, 0, 0, 0, 16, 16, 16, offset);
                    assertTrue(
                            end == SectionPacketCodec.write(input, actual, offset) && Arrays.equals(expected, actual));
                    assertTrue(SectionPacketCodec.write(input, new byte[end - 1], offset) == -1);
                    var original = make(target, 1309);
                    var ours = make(target, 1309);
                    assertTrue(SectionPacketCodec.read(ours, Arrays.copyOf(actual, end - 1), offset) == -1);
                    byte[] before = new byte[16907], after = new byte[16907];
                    assertTrue(ours.getChunkSectionData(after, 0, 0, 0, 16, 16, 16, offset)
                            == original.getChunkSectionData(before, 0, 0, 0, 16, 16, 16, offset));
                    assertArrayEquals(before, after);
                    assertTrue(original.setChunkSectionData(expected, 0, 0, 0, 16, 16, 16, offset) == end);
                    assertTrue(SectionPacketCodec.read(ours, expected, offset) == end);
                    assertTrue(Arrays.equals(ours.blocks, original.blocks)
                            && Arrays.equals(ours.lightData, original.lightData));
                    assertArrayEquals(ours.biome, original.biome);
                    assertArrayEquals(
                            ours.data == null ? null : ours.data.data,
                            original.data == null ? null : original.data.data);
                }
    }
}
