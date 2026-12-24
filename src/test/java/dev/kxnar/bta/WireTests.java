package dev.kxnar.bta;

import dev.kxnar.bta.world.SectionPacketCodec;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;

final class WireTests {
    private static ChunkSection make(int mask, int seed) {
        var rng = new Random(seed);
        var section = new ChunkSection(null, 4);
        if ((mask & 1) != 0) {
            section.blocks = new short[4096];
            for (int i = 0; i < 4096; i++) section.blocks[i] = (short) rng.nextInt();
        }
        if ((mask & 2) != 0) {
            section.data = new ChunkUnsignedByteArray(16, 16, 16);
            rng.nextBytes(section.data.data);
        }
        if ((mask & 4) != 0) rng.nextBytes(section.lightData = new byte[4096]);
        rng.nextBytes(section.biome);
        return section;
    }

    static void run() {
        for (int source = 0; source < 8; source++)
            for (int target = 0; target < 8; target++)
                for (int offset = 0; offset < 4; offset++) {
                    var input = make(source, source * 17 + offset);
                    byte[] expected = new byte[16907], actual = new byte[16907];
                    Arrays.fill(actual, (byte) 55);
                    Arrays.fill(expected, (byte) 55);
                    int end = input.getChunkSectionData(expected, 0, 0, 0, 16, 16, 16, offset);
                    assert end == SectionPacketCodec.write(input, actual, offset) && Arrays.equals(expected, actual);
                    assert SectionPacketCodec.write(input, new byte[end - 1], offset) == -1;
                    var stock = make(target, 1309);
                    var test = make(target, 1309);
                    assert SectionPacketCodec.read(test, Arrays.copyOf(actual, end - 1), offset) == -1;
                    byte[] before = new byte[16907], after = new byte[16907];
                    assert test.getChunkSectionData(after, 0, 0, 0, 16, 16, 16, offset)
                            == stock.getChunkSectionData(before, 0, 0, 0, 16, 16, 16, offset);
                    assert Arrays.equals(before, after);
                    assert stock.setChunkSectionData(expected, 0, 0, 0, 16, 16, 16, offset) == end;
                    assert SectionPacketCodec.read(test, expected, offset) == end;
                    assert Arrays.equals(test.blocks, stock.blocks) && Arrays.equals(test.lightData, stock.lightData);
                    assert Arrays.equals(test.biome, stock.biome);
                    assert Arrays.equals(
                            test.data == null ? null : test.data.data, stock.data == null ? null : stock.data.data);
                }
    }
}
