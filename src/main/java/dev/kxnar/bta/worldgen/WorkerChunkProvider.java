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

/**
 * The columns that a {@link WorkerWorld} consists of: the nine that the worker holds, and a private copy of any other that
 * a labyrinth or the like reaches. What was written to the copies is passed on as {@link DistantWrites}.
 */
final class WorkerChunkProvider implements ChunkProvider {
    /** Stands for columns that are too far away. Nothing can be written to it, while BTA's empty chunk would remember. */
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
    private static final int FURTHEST_COPY = 12;

    private WorkerWorld world;
    /** What is given out for columns that are too far away. */
    private Chunk nowhere;
    /** By z and then x. */
    private final Chunk[] held = new Chunk[9];

    private int centreX, centreZ;
    private boolean isDecorating;
    /** The thread that decorates. */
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
        isDecorating = true;
    }

    /** Returns what was written beyond the held columns. */
    List<DistantWrites> decorationEnds() {
        isDecorating = false;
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

    /** Whether a block can be written straight into the arrays of this column. */
    boolean isWritable(Chunk chunk) {
        return chunk != nowhere;
    }

    /** One of the nine columns, or null. */
    Chunk held(int x, int z) {
        int dx = x - centreX + 1, dz = z - centreZ + 1;
        return dx < 0 || dz < 0 || dx > 2 || dz > 2 || !isDecorating ? null : held[dz * 3 + dx];
    }

    /** One of the nine columns or a copy of another one. Never null. */
    Chunk column(int x, int z) {
        Chunk chunk = held(x, z);
        return chunk != null ? chunk : copyOutside(x, z);
    }

    private Chunk copyOutside(int x, int z) {
        // Something that a feature created may still look here after its column went live.
        if (!isDecorating
                || TickSlicer.logicalThread() != owner
                || Math.abs(x - centreX) > FURTHEST_COPY
                || Math.abs(z - centreZ) > FURTHEST_COPY) return nowhere;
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
        return "Worker";
    }

    @Override
    public void unloadAllChunks() {}

    /** A writable copy of a column that somebody else owns. */
    private static final class CopiedColumn {
        final Chunk copy;
        /** By section, as they were at first. Null if there was nothing. */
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
                // Read once each, as the owner may exchange them at any time.
                short[] blocks = from.blocks;
                var data = from.data;
                byte[] light = from.lightData;
                to.biome = from.biome.clone();
                if (light != null) to.lightData = light.clone();
                if (blocks == null) continue;
                originalBlocks[i] = blocks.clone();
                to.blocks = originalBlocks[i].clone();
                if (data != null && data.data != null) {
                    originalData[i] = data.data.clone();
                    to.data = new ChunkUnsignedByteArray(16, 16, 16, originalData[i].clone());
                }
            }
        }

        /** The cells that are different now, or null if none are. */
        DistantWrites changes() {
            var cells = new IntArrayList();
            for (int i = 0; i < 16; i++) {
                ChunkSection section = copy.getSection(i);
                if (section.blocks == null) continue;
                for (int cell = 0; cell < 4096; cell++) {
                    int oldId = BlockCells.id(originalBlocks[i], cell);
                    int oldData = originalData[i] == null ? 0 : originalData[i][cell] & 255;
                    int id = BlockCells.id(section.blocks, cell);
                    int data = section.data == null ? 0 : section.data.data[cell] & 255;
                    if (id == oldId && data == oldData) continue;
                    cells.add(i << 12 | cell);
                    cells.add(id << 8 | data);
                }
            }
            if (cells.isEmpty()) return null;
            return new DistantWrites(
                    copy.pos.x, copy.pos.z, cells.toIntArray(), new ArrayList<>(copy.tileEntityMap.values()));
        }
    }
}
