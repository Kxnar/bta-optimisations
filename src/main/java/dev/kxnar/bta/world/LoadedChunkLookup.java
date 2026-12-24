package dev.kxnar.bta.world;

import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkPos;

/** Resident lookups that skip the provider map. Game thread only, null or a real lookup elsewhere. */
public interface LoadedChunkLookup {
    Chunk btaopt$hit(ChunkPos key);
    /** The column of the last positive lookup if it is this one. */
    Chunk btaopt$current(int x, int z);

    boolean btaopt$probe(int x, int z);

    ChunkPos[] btaopt$positions(long searchArea);

    boolean btaopt$loaded(int x, int z, int maxX, int maxZ);
}
