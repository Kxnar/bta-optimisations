package btaoptimisations.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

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
    void readsLikeBta() {
        for (int source = 0; source < 8; source++)
            for (int target = 0; target < 8; target++)
                for (int offset = 0; offset < 4; offset++) {
                    byte[] packet = new byte[16907];
                    int end =
                            make(source, source * 17 + offset).getChunkSectionData(packet, 0, 0, 0, 16, 16, 16, offset);
                    var expected = make(target, 1309);
                    var actual = make(target, 1309);

                    assertEquals(-1, SectionPacketCodec.read(actual, Arrays.copyOf(packet, end - 1), offset));
                    assertSame(expected, actual);
                    assertEquals(end, expected.setChunkSectionData(packet, 0, 0, 0, 16, 16, 16, offset));
                    assertEquals(end, SectionPacketCodec.read(actual, packet, offset));
                    assertSame(expected, actual);
                }
    }

    private static void assertSame(ChunkSection expected, ChunkSection actual) {
        assertArrayEquals(expected.blocks, actual.blocks);
        assertArrayEquals(expected.lightData, actual.lightData);
        assertArrayEquals(expected.biome, actual.biome);
        assertArrayEquals(
                expected.data == null ? null : expected.data.data, actual.data == null ? null : actual.data.data);
    }
}
