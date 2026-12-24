package dev.kxnar.bta.worldgen;

import java.util.Arrays;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;

/** The arrays inside BTA's {@link ChunkGeneratorResult}, which is a column while it is being generated. */
public interface GeneratedBlocks {
    static GeneratedBlocks of(ChunkGeneratorResult result) {
        return (GeneratedBlocks) result;
    }

    /** By section. Null for one that is all air. */
    short[][] btaopt$blocks();

    /** How many blocks each section has that are not air. BTA drops the sections without any. */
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
