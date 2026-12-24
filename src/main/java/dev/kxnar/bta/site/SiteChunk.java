package dev.kxnar.bta.site;

import net.minecraft.core.world.World;

/** Mixed into Chunk. */
public interface SiteChunk {
    void btaopt$world(World world);
    /** Bumped on every block change, on whichever thread owns the chunk. */
    int btaopt$edits();
    void btaopt$edited();
    /** No block in this column reacts to being loaded. */
    void btaopt$quiet(boolean value);
    boolean btaopt$quiet();
    /** Reset per-column mixin state when a pooled Chunk is reused. */
    void btaopt$reset();
}
