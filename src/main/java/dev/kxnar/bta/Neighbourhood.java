package dev.kxnar.bta;

import net.minecraft.core.world.pos.ChunkPos;

public interface Neighbourhood {
    Requests.Residents btaopt$residents();
    net.minecraft.core.world.chunk.Chunk btaopt$hit(ChunkPos key,boolean allowUndecorated);
    net.minecraft.core.world.chunk.Chunk btaopt$current(int x, int z);
    boolean btaopt$probe(int x,int z);
    ChunkPos[] btaopt$positions(long searchArea);
    boolean btaopt$loaded(int x, int z, int maxX, int maxZ);
}
