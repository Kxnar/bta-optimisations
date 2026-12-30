package dev.kxnar.bta.worldgen;

import java.util.Arrays;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;

/** The arrays inside BTA's {@link ChunkGeneratorResult}, which is a column while it is being generated. */
public interface GeneratedBlocks {
    static GeneratedBlocks of(ChunkGeneratorResult result) {
        return (GeneratedBlocks) result;
    }

    /** Independent input for BTA when auditing a generator. */
    static ChunkGeneratorResult copy(ChunkGeneratorResult result) {
        var original = GeneratedBlocks.of(result);
        var blocks = original.btaopt$blocks().clone();
        for (int i = 0; i < 16; i++) if (blocks[i] != null) blocks[i] = blocks[i].clone();
        var copy = new ChunkGeneratorResult();
        GeneratedBlocks.of(copy).btaopt$set(blocks, original.btaopt$counts());
        return copy;
    }

    /** By section, and null for a section of air. The index in a section is {@link dev.kxnar.bta.world.BlockCells}'s. */
    short[][] btaopt$blocks();

    /** How many cells of each section are not air. BTA drops the sections with 0. */
    int[] btaopt$counts();

    default void btaopt$set(short[][] blocks, int[] counts) {
        System.arraycopy(blocks, 0, btaopt$blocks(), 0, 16);
        System.arraycopy(counts, 0, btaopt$counts(), 0, 16);
    }

    default boolean btaopt$sameAs(GeneratedBlocks other) {
        return Arrays.equals(btaopt$counts(), other.btaopt$counts())
                && Arrays.deepEquals(btaopt$blocks(), other.btaopt$blocks());
    }
}
