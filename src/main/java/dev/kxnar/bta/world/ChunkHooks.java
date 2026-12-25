package dev.kxnar.bta.world;

import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;

/** What we keep in each of BTA's {@link Chunk}s. */
public interface ChunkHooks {
    static ChunkHooks of(Chunk chunk) {
        return (ChunkHooks) (Object) chunk;
    }

    /** Moves the column into another world. */
    void btaopt$setWorld(World world);

    /** Grows with every block that changes, on whichever thread owns the column. */
    int btaopt$edits();

    void btaopt$countEdit();

    /** Whether no block of this column does anything when it is loaded. */
    boolean btaopt$ignoresLoading();

    void btaopt$setIgnoresLoading(boolean value);

    /** See {@link RandomTickBands}. */
    long btaopt$tickBands();

    void btaopt$setTickBands(long bands);

    /** See {@link dev.kxnar.bta.lighting.UnlitLava}. Null if there is none. */
    byte[] btaopt$unlitLava();

    void btaopt$setUnlitLava(byte[] light);

    /** Forgets everything here, for a column that is used again somewhere else. */
    void btaopt$reset();
}
