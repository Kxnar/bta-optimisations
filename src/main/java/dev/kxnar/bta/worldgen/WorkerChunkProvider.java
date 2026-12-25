package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.world.BlockCells;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.ChunkPosc;
import net.minecraft.core.world.pos.ChunkTilePosc;

/** Up to nine held columns plus private copies of anything a feature reaches beyond them. */
final class WorkerChunkProvider implements ChunkProvider {
    /** Swallows writes far outside the decorated area. BTA's empty chunk would remember them. */
    private static final class Nowhere extends Chunk {
        Nowhere(World world) {
            super(world, new ChunkPos(0, 0));
            neverSave = true;
        }

        @Override
        public boolean setBlockIdDataRaw(ChunkTilePosc pos, int id, int data) {
            return false;
        }

        @Override
        public boolean setBlockIdData(ChunkTilePosc pos, int id, int data) {
            return false;
        }

        @Override
        public boolean setBlockId(ChunkTilePosc pos, int id) {
            return false;
        }

        @Override
        public boolean setBlockData(ChunkTilePosc pos, int data) {
            return false;
        }

        @Override
        public boolean setTileEntity(ChunkTilePosc pos, TileEntity e) {
            return false;
        }

        @Override
        public TileEntity getTileEntity(ChunkTilePosc pos) {
            return null;
        }

        @Override
        public boolean addEntity(Entity entity) {
            return true;
        }

        @Override
        public boolean isChunkEmpty() {
            return true;
        }
    }

    /** Labyrinths can be this many columns wide. */
    private static final int REACH = 12;

    private WorkerWorld world;
    private Chunk nowhere;
    private final Chunk[] held = new Chunk[9];
    private int centreX, centreZ;
    private boolean decorating;
    private Thread owner;
    private final List<CopiedColumn> copies = new ArrayList<>();

    void bind(WorkerWorld world) {
        this.world = world;
        nowhere = new Nowhere(world);
    }

    void decorationBegins(int x, int z, Chunk[] columns) {
        centreX = x;
        centreZ = z;
        System.arraycopy(columns, 0, held, 0, 9);
        owner = Thread.currentThread();
        decorating = true;
    }

    /** Returns what was written beyond the held columns. */
    List<DistantWrites> decorationEnds() {
        decorating = false;
        Arrays.fill(held, null);
        if (copies.isEmpty()) return List.of();
        var result = new ArrayList<DistantWrites>();
        for (CopiedColumn copied : copies) {
            DistantWrites writes = copied.changes();
            if (writes != null) result.add(writes);
        }
        copies.clear();
        return result;
    }

    /** Writes to it cannot be swallowed or redirected. */
    boolean isWritable(Chunk chunk) {
        return chunk != nowhere;
    }

    Chunk held(int x, int z) {
        int dx = x - centreX + 1, dz = z - centreZ + 1;
        return (dx | dz) < 0 || dx > 2 || dz > 2 || !decorating ? null : held[dz * 3 + dx];
    }

    Chunk column(int x, int z) {
        Chunk chunk = held(x, z);
        return chunk != null ? chunk : copyOutside(x, z);
    }

    private Chunk copyOutside(int x, int z) {
        // Something that a feature created may still look here after its column went live.
        if (!decorating
                || TickSlicer.logicalThread() != owner
                || Math.abs(x - centreX) > REACH
                || Math.abs(z - centreZ) > REACH) return nowhere;
        for (CopiedColumn copied : copies) if (copied.copy.pos.x == x && copied.copy.pos.z == z) return copied.copy;
        CopiedColumn copied = new CopiedColumn(world, world.pipeline.terrainAt(world, x, z), x, z);
        copies.add(copied);
        return copied.copy;
    }

    @Override
    public boolean isChunkLoaded(ChunkPosc pos) {
        return held(pos.x(), pos.z()) != null;
    }

    @Override
    public boolean isChunkLoaded(int x, int z) {
        return held(x, z) != null;
    }

    @Override
    public Chunk provideChunk(ChunkPosc pos, boolean priority) {
        return column(pos.x(), pos.z());
    }

    @Override
    public Chunk provideChunk(int x, int z) {
        return column(x, z);
    }

    @Override
    public Chunk prepareChunk(ChunkPosc pos, boolean priority) {
        return column(pos.x(), pos.z());
    }

    @Override
    public void regenerateChunk(ChunkPosc pos) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void populate(ChunkPosc pos) {}

    @Override
    public void setCurrentChunkOver(ChunkPosc pos) {}

    @Override
    public boolean saveChunks(boolean now, ProgressListener progress) {
        return true;
    }

    @Override
    public boolean tick() {
        return false;
    }

    @Override
    public boolean canSave() {
        return false;
    }

    @Override
    public String getInfoString() {
        return "Worker site";
    }

    @Override
    public void unloadAllChunks() {}

    /** A writable copy of a column that somebody else owns. */
    private static final class CopiedColumn {
        final Chunk copy;
        private final short[][] originalBlocks = new short[16][];
        private final byte[][] originalData = new byte[16][];

        CopiedColumn(WorkerWorld world, Chunk base, int x, int z) {
            copy = new Chunk(world, new ChunkPos(x, z));
            copy.isTerrainPopulated = true;
            copy.heightMap = base.heightMap.clone();
            copy.temperature = base.temperature;
            copy.humidity = base.humidity;
            copy.variety = base.variety;
            for (int i = 0; i < 16; i++) {
                ChunkSection from = base.getSection(i), to = copy.getSection(i);
                short[] blocks = from.blocks;
                var meta = from.data;
                byte[] light = from.lightData;
                to.biome = from.biome.clone();
                if (light != null) to.lightData = light.clone();
                if (blocks == null) continue;
                originalBlocks[i] = blocks.clone();
                to.blocks = originalBlocks[i].clone();
                if (meta != null && meta.data != null) {
                    originalData[i] = meta.data.clone();
                    to.data = new ChunkUnsignedByteArray(16, 16, 16, originalData[i].clone());
                }
            }
        }

        DistantWrites changes() {
            var cells = new IntArrayList();
            for (int i = 0; i < 16; i++) {
                ChunkSection section = copy.getSection(i);
                if (section.blocks == null) continue;
                for (int cell = 0; cell < 4096; cell++) {
                    int id = section.blocks[cell] & BlockCells.ID_MASK,
                            old = originalBlocks[i] == null ? 0 : originalBlocks[i][cell] & BlockCells.ID_MASK;
                    int meta = section.data == null ? 0 : section.data.data[cell] & 255,
                            before = originalData[i] == null ? 0 : originalData[i][cell] & 255;
                    if (id == old && meta == before) continue;
                    cells.add(i << 12 | cell);
                    cells.add(id << 8 | meta);
                }
            }
            if (cells.isEmpty()) return null;
            return new DistantWrites(
                    copy.pos.x, copy.pos.z, cells.toIntArray(), new ArrayList<>(copy.tileEntityMap.values()));
        }
    }
}
