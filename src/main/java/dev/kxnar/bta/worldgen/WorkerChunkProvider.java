package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.pacing.TickSlicer;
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
        public boolean setBlockIdDataRaw(ChunkTilePosc p, int id, int data) {
            return false;
        }

        @Override
        public boolean setBlockIdData(ChunkTilePosc p, int id, int data) {
            return false;
        }

        @Override
        public boolean setBlockId(ChunkTilePosc p, int id) {
            return false;
        }

        @Override
        public boolean setBlockData(ChunkTilePosc p, int data) {
            return false;
        }

        @Override
        public boolean setTileEntity(ChunkTilePosc p, TileEntity e) {
            return false;
        }

        @Override
        public TileEntity getTileEntity(ChunkTilePosc p) {
            return null;
        }

        @Override
        public boolean addEntity(Entity e) {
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
    private final Chunk[] near = new Chunk[9];
    private int cx, cz;
    private boolean open;
    private Thread owner;
    private final List<Overlay> overlays = new ArrayList<>();

    void bind(WorkerWorld world) {
        this.world = world;
        nowhere = new Nowhere(world);
    }

    void enter(int x, int z, Chunk[] held) {
        cx = x;
        cz = z;
        System.arraycopy(held, 0, near, 0, 9);
        owner = Thread.currentThread();
        open = true;
    }

    /** Returns what was written beyond the held columns. */
    List<DistantWrites> leave() {
        open = false;
        Arrays.fill(near, null);
        if (overlays.isEmpty()) return List.of();
        var result = new ArrayList<DistantWrites>();
        for (Overlay overlay : overlays) {
            DistantWrites spill = overlay.spill();
            if (spill != null) result.add(spill);
        }
        overlays.clear();
        return result;
    }

    /** Writes to it cannot be swallowed or redirected. */
    boolean exclusive(Chunk chunk) {
        return chunk != nowhere;
    }

    Chunk held(int x, int z) {
        int dx = x - cx + 1, dz = z - cz + 1;
        return (dx | dz) < 0 || dx > 2 || dz > 2 || !open ? null : near[dz * 3 + dx];
    }

    Chunk column(int x, int z) {
        Chunk chunk = held(x, z);
        return chunk != null ? chunk : beyond(x, z);
    }

    private Chunk beyond(int x, int z) {
        // Something that a feature created may still look here after its column went live.
        if (!open || TickSlicer.self() != owner || Math.abs(x - cx) > REACH || Math.abs(z - cz) > REACH) return nowhere;
        for (Overlay overlay : overlays) if (overlay.copy.pos.x == x && overlay.copy.pos.z == z) return overlay.copy;
        Overlay overlay = new Overlay(world, world.pipeline.peek(world, x, z), x, z);
        overlays.add(overlay);
        return overlay.copy;
    }

    @Override
    public boolean isChunkLoaded(ChunkPosc p) {
        return held(p.x(), p.z()) != null;
    }

    @Override
    public boolean isChunkLoaded(int x, int z) {
        return held(x, z) != null;
    }

    @Override
    public Chunk provideChunk(ChunkPosc p, boolean priority) {
        return column(p.x(), p.z());
    }

    @Override
    public Chunk provideChunk(int x, int z) {
        return column(x, z);
    }

    @Override
    public Chunk prepareChunk(ChunkPosc p, boolean priority) {
        return column(p.x(), p.z());
    }

    @Override
    public void regenerateChunk(ChunkPosc p) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void populate(ChunkPosc p) {}

    @Override
    public void setCurrentChunkOver(ChunkPosc p) {}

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
    private static final class Overlay {
        final Chunk copy;
        private final short[][] ids = new short[16][];
        private final byte[][] data = new byte[16][];

        Overlay(WorkerWorld world, Chunk base, int x, int z) {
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
                ids[i] = blocks.clone();
                to.blocks = ids[i].clone();
                if (meta != null && meta.data != null) {
                    data[i] = meta.data.clone();
                    to.data = new ChunkUnsignedByteArray(16, 16, 16, data[i].clone());
                }
            }
        }

        DistantWrites spill() {
            var cells = new IntArrayList();
            for (int i = 0; i < 16; i++) {
                ChunkSection section = copy.getSection(i);
                if (section.blocks == null) continue;
                for (int k = 0; k < 4096; k++) {
                    int id = section.blocks[k] & 0x3fff, old = ids[i] == null ? 0 : ids[i][k] & 0x3fff;
                    int meta = section.data == null ? 0 : section.data.data[k] & 255,
                            before = data[i] == null ? 0 : data[i][k] & 255;
                    if (id == old && meta == before) continue;
                    cells.add(i << 12 | k);
                    cells.add(id << 8 | meta);
                }
            }
            if (cells.isEmpty()) return null;
            return new DistantWrites(
                    copy.pos.x, copy.pos.z, cells.toIntArray(), new ArrayList<>(copy.tileEntityMap.values()));
        }
    }
}
