package dev.kxnar.bta.world;

import net.minecraft.core.world.World;

/** Mixed into Chunk. */
public interface ChunkHooks {
    void btaopt$world(World world);
    /** Bumped on every block change, on whichever thread owns the chunk. */
    int btaopt$edits();

    void btaopt$edited();
    /** No block in this column reacts to being loaded. */
    void btaopt$quiet(boolean value);

    boolean btaopt$quiet();
    /** See {@link dev.kxnar.bta.lighting.UnlitLava}, or null. */
    byte[] btaopt$embers();

    void btaopt$embers(byte[] light);
    /** Reset per-column mixin state when a pooled Chunk is reused. */
    void btaopt$reset();
}
